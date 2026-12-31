package com.kb.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kb.common.DistributedLockService;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.rag.LlmGateway;
import com.kb.rag.LlmText;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronously compresses dialogue turns that have rolled out of the recent
 * sliding window into {@code chat_session.summary}, keeping long conversations
 * coherent without growing prompt size unboundedly.
 */
@Service
public class ChatSummaryService {

    private static final Logger log = LoggerFactory.getLogger(ChatSummaryService.class);
    private static final String SUMMARY_LOCK_PREFIX = "kb:lock:chat:summary:";
    private static final Duration SUMMARY_LOCK_TTL = Duration.ofSeconds(120);
    private static final int MAX_OVERFLOW_INCREMENT = 12;
    private static final int MAX_OVERFLOW_INITIAL = 20;
    private static final int MAX_SINGLE_MESSAGE_CHARS = 500;
    private static final String SUMMARY_SYSTEM = """
            你负责把多轮技术/知识库问答中较早的对话压缩为简洁的中文摘要，供后续对话理解上下文。
            要求：
            1. 保留关键主题、专有名词、文件名、配置项、报错码、结论与用户已确认的前提。
            2. 不要编造未出现的信息，不要保留寒暄或重复内容。
            3. 直接输出纯文本摘要（可用简短分点），不要加标题或解释，控制在 400 字以内。
            """;

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final LlmGateway llmGateway;
    private final KbProperties props;
    private final DistributedLockService lockService;
    private final Set<Long> inFlightSessions = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ChatSummaryService(ChatSessionMapper sessionMapper, ChatMessageMapper messageMapper,
                              LlmGateway llmGateway, KbProperties props) {
        this(sessionMapper, messageMapper, llmGateway, props, DistributedLockService.localOnly());
    }

    @Autowired
    public ChatSummaryService(ChatSessionMapper sessionMapper, ChatMessageMapper messageMapper,
                              LlmGateway llmGateway, KbProperties props,
                              DistributedLockService lockService) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.llmGateway = llmGateway;
        this.props = props;
        this.lockService = lockService == null ? DistributedLockService.localOnly() : lockService;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public void triggerIfNeeded(Long sessionId) {
        if (sessionId == null || !props.getChat().isSummaryEnabled()) {
            return;
        }
        if (!inFlightSessions.add(sessionId)) {
            return;
        }
        try {
            executor.submit(() -> {
                try {
                    refreshSummarySync(sessionId);
                } finally {
                    inFlightSessions.remove(sessionId);
                }
            });
        } catch (RuntimeException e) {
            inFlightSessions.remove(sessionId);
            log.debug("Skipped async summary submission for session {}: {}", sessionId, e.toString());
        }
    }

    /**
     * Synchronously evaluates and updates {@code chat_session.summary} when the
     * session's successful dialogue turns exceed the configured window and trigger.
     *
     * @return {@code true} if a new summary was generated and persisted.
     */
    boolean refreshSummarySync(Long sessionId) {
        if (sessionId == null || !props.getChat().isSummaryEnabled()) {
            return false;
        }
        String lockKey = SUMMARY_LOCK_PREFIX + sessionId;
        String lockToken = UUID.randomUUID().toString();
        if (!lockService.tryLock(lockKey, lockToken, SUMMARY_LOCK_TTL)) {
            return false;
        }
        try {
            ChatSession session = sessionMapper.selectById(sessionId);
            if (session == null) {
                return false;
            }
            List<ChatMessage> rows = messageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                    .eq(ChatMessage::getSessionId, sessionId)
                    .eq(ChatMessage::getStatus, "success")
                    .in(ChatMessage::getRole, List.of("user", "assistant"))
                    .orderByAsc(ChatMessage::getId));
            List<ChatMessage> valid = rows.stream()
                    .filter(m -> m.getContent() != null && !m.getContent().isBlank())
                    .toList();

            int window = Math.max(1, props.getChat().getWindowSize());
            int trigger = Math.max(window + 2, props.getChat().getSummaryTriggerMessages());
            if (valid.size() < trigger) {
                return false;
            }

            int overflowCount = valid.size() - window;
            String existingSummary = session.getSummary() == null ? "" : session.getSummary().trim();
            int refreshInterval = Math.max(1, props.getChat().getSummaryRefreshInterval());
            if (!existingSummary.isEmpty() && overflowCount % refreshInterval != 0) {
                return false;
            }

            List<ChatMessage> overflow = valid.subList(0, overflowCount);
            int maxSlice = existingSummary.isEmpty() ? MAX_OVERFLOW_INITIAL : MAX_OVERFLOW_INCREMENT;
            List<ChatMessage> slice = overflow.size() > maxSlice
                    ? overflow.subList(overflow.size() - maxSlice, overflow.size())
                    : overflow;

            StringBuilder prompt = new StringBuilder();
            if (!existingSummary.isEmpty()) {
                prompt.append("已有早期摘要：\n").append(existingSummary).append("\n\n");
                prompt.append("新增待并入的较早对话：\n");
            } else {
                prompt.append("待压缩的较早对话：\n");
            }
            for (ChatMessage msg : slice) {
                String content = msg.getContent().trim();
                if (content.length() > MAX_SINGLE_MESSAGE_CHARS) {
                    content = content.substring(0, MAX_SINGLE_MESSAGE_CHARS) + "…";
                }
                prompt.append("user".equals(msg.getRole()) ? "用户：" : "助手：")
                        .append(content).append('\n');
            }
            prompt.append("\n请输出更新后的精简摘要：");

            String raw = llmGateway.complete(SUMMARY_SYSTEM, prompt.toString());
            String cleaned = normalizeSummary(raw, props.getChat().getSummaryMaxChars());
            if (cleaned.isEmpty()) {
                return false;
            }
            ChatSession update = new ChatSession();
            update.setId(sessionId);
            update.setSummary(cleaned);
            sessionMapper.updateById(update);
            log.info("Updated async summary for session {} ({} total msgs, {} chars)",
                    sessionId, valid.size(), cleaned.length());
            return true;
        } catch (Exception e) {
            log.warn("Async chat summary failed for session {}: {}", sessionId, e.toString());
            return false;
        } finally {
            lockService.unlock(lockKey, lockToken);
        }
    }

    private String normalizeSummary(String raw, int maxChars) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = LlmText.stripThinkAndFences(raw)
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        int limit = Math.max(100, maxChars);
        if (text.length() > limit) {
            text = text.substring(0, limit).trim();
        }
        return text;
    }
}
