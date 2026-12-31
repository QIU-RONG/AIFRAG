package com.kb.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.rag.LlmGateway;
import com.kb.rag.PromptBuilder;
import com.kb.rag.RagService;
import com.kb.rag.model.Citation;
import com.kb.rag.model.DialogueMessage;
import com.kb.rag.model.RetrievalOutcome;
import com.kb.security.OwnershipService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Bridges blocking retrieval + Spring AI's stream to a Spring MVC SseEmitter.
 * SSE order: citations -> delta* -> done (or error). Client disconnect and the
 * explicit cancel endpoint both dispose the model subscription and persist the
 * partial answer with status cancelled.
 */
@Service
public class ChatStreamService {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamService.class);
    private static final int MAX_ERROR_MESSAGE = 1000;

    private final OwnershipService ownershipService;
    private final ChatStreamRegistry registry;
    private final ChatCancelBus cancelBus;
    private final ChatMemoryService memoryService;
    private final ChatSummaryService summaryService;
    private final RagService ragService;
    private final LlmGateway llmGateway;
    private final PromptBuilder promptBuilder;
    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final ObjectMapper objectMapper;
    private final KbProperties props;
    private final TransactionTemplate transactionTemplate;
    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService heartbeatScheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "chat-heartbeat");
        t.setDaemon(true);
        return t;
    });

    public ChatStreamService(OwnershipService ownershipService, ChatStreamRegistry registry,
                             ChatMemoryService memoryService, RagService ragService, LlmGateway llmGateway,
                             PromptBuilder promptBuilder, ChatSessionMapper sessionMapper,
                             ChatMessageMapper messageMapper, ObjectMapper objectMapper,
                             KbProperties props, PlatformTransactionManager transactionManager) {
        this(ownershipService, registry, ChatCancelBus.noop(), memoryService, null, ragService, llmGateway,
                promptBuilder, sessionMapper, messageMapper, objectMapper, props, transactionManager);
    }

    @Autowired
    public ChatStreamService(OwnershipService ownershipService, ChatStreamRegistry registry,
                             ChatCancelBus cancelBus, ChatMemoryService memoryService,
                             ChatSummaryService summaryService, RagService ragService, LlmGateway llmGateway,
                             PromptBuilder promptBuilder, ChatSessionMapper sessionMapper,
                             ChatMessageMapper messageMapper, ObjectMapper objectMapper,
                             KbProperties props, PlatformTransactionManager transactionManager) {
        this.ownershipService = ownershipService;
        this.registry = registry;
        this.cancelBus = cancelBus == null ? ChatCancelBus.noop() : cancelBus;
        this.memoryService = memoryService;
        this.summaryService = summaryService;
        this.ragService = ragService;
        this.llmGateway = llmGateway;
        this.promptBuilder = promptBuilder;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.objectMapper = objectMapper;
        this.props = props;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.cancelBus.registerLocalHandler(this::cancelLocal);
    }

    @PreDestroy
    public void shutdown() {
        streamExecutor.shutdownNow();
        heartbeatScheduler.shutdownNow();
    }

    public SseEmitter createStream(Long userId, Long sessionId, String question) {
        return createStream(userId, sessionId, question, null);
    }

    public SseEmitter createStream(Long userId, Long sessionId, String question, String modeOverride) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            throw ApiException.badRequest("问题不能为空");
        }
        if (q.length() > props.getChat().getMaxQuestionChars()) {
            throw ApiException.badRequest("问题长度超过限制");
        }
        String requestedMode = modeOverride == null || modeOverride.isBlank() ? null : modeOverride.trim().toLowerCase();
        if (requestedMode != null && !List.of("vector", "hybrid", "hybrid-rerank").contains(requestedMode)) {
            throw ApiException.badRequest("不支持的检索模式: " + modeOverride);
        }
        ChatSession session = ownershipService.requireSession(userId, sessionId);
        // Ownership + vector-space validation up front, before any message row is written.
        ownershipService.requireQueryableKbs(userId,
                session.getKbIds() == null ? List.of() : List.of(session.getKbIds()));
        if (registry.hasActive(sessionId)) {
            throw ApiException.conflict("该会话正在生成回答，请先停止或等待完成");
        }

        OffsetDateTime now = OffsetDateTime.now();
        long userMessageId = IdWorker.getId();
        long assistantMessageId = IdWorker.getId();
        SseEmitter emitter = new SseEmitter(props.getChat().getSseTimeoutMs());
        ChatStreamHandle handle = new ChatStreamHandle(assistantMessageId, userId, sessionId, q,
                emitter, System.currentTimeMillis());
        // Reserve the per-session slot atomically BEFORE writing any message rows.
        // Concurrent requests that lose here leave no orphan messages behind.
        if (!registry.register(handle)) {
            throw ApiException.conflict("该会话正在生成回答，请先停止或等待完成");
        }
        try {
            // Load history before inserting the current messages; otherwise a Redis
            // miss would rebuild the window from DB and include the current question.
            handle.history = memoryService.load(userId, sessionId);
            transactionTemplate.executeWithoutResult(status -> {
                ChatMessage userMessage = new ChatMessage();
                userMessage.setId(userMessageId);
                userMessage.setSessionId(sessionId);
                userMessage.setUserId(userId);
                userMessage.setRole("user");
                userMessage.setContent(q);
                userMessage.setStatus("success");
                userMessage.setCreatedAt(now);
                userMessage.setUpdatedAt(now);
                messageMapper.insert(userMessage);

                ChatMessage assistantMessage = new ChatMessage();
                assistantMessage.setId(assistantMessageId);
                assistantMessage.setSessionId(sessionId);
                assistantMessage.setUserId(userId);
                assistantMessage.setRole("assistant");
                assistantMessage.setContent("");
                assistantMessage.setStatus("generating");
                assistantMessage.setModel(props.getAi().getChatModel());
                assistantMessage.setCreatedAt(now);
                assistantMessage.setUpdatedAt(now);
                messageMapper.insert(assistantMessage);

                session.setUpdatedAt(now);
                if (session.getTitle() == null || session.getTitle().isBlank() || "新对话".equals(session.getTitle())) {
                    String title = q.length() > 30 ? q.substring(0, 30) + "…" : q;
                    session.setTitle(title);
                }
                sessionMapper.updateById(session);
            });
        } catch (RuntimeException | Error e) {
            registry.remove(handle.messageId);
            throw e;
        }

        emitter.onCompletion(() -> finalizeStream(handle, "cancelled", "客户端连接已关闭", null));
        emitter.onError(t -> finalizeStream(handle, "cancelled", "客户端连接已中断", null));
        emitter.onTimeout(() -> finalizeStream(handle, "failed", "生成超时", null));

        scheduleHeartbeat(handle);
        streamExecutor.submit(() -> run(handle, session, requestedMode));
        return emitter;
    }

    private void run(ChatStreamHandle handle, ChatSession session, String modeOverride) {
        try {
            List<DialogueMessage> history = handle.history == null ? List.of() : handle.history;
            memoryService.append(handle.userId, handle.sessionId, "user", handle.question);
            if (handle.finished.get()) {
                return;
            }
            String sessionSummary = session.getSummary();
            RetrievalOutcome outcome = ragService.retrieve(handle.userId, handle.question, history,
                    sessionSummary, session.getKbIds(), modeOverride);
            if (handle.finished.get()) {
                return;
            }
            handle.citations = outcome.isRefused() ? List.of() : List.copyOf(outcome.getCitations());
            handle.refused = outcome.isRefused();
            persistCitations(handle);
            ChatDtos.CitationsEvent citationsEvent = new ChatDtos.CitationsEvent(
                    handle.messageId, handle.citations, outcome.isRefused(), outcome.getRefusalReason(),
                    outcome.getRewrittenQuery(), outcome.getKeywords(), outcome.getRequestedMode(),
                    outcome.getEffectiveMode(), outcome.getEvidenceMode(), outcome.getRetrievalMs());
            sendEvent(handle, "citations", citationsEvent);
            if (handle.finished.get()) {
                return;
            }

            if (outcome.isRefused()) {
                String refusal = props.getRag().getRefusalText();
                synchronized (handle.contentLock) {
                    handle.content.append(refusal);
                }
                handle.firstTokenMs = System.currentTimeMillis() - handle.startMs;
                sendEvent(handle, "delta", new ChatDtos.DeltaEvent(handle.messageId, refusal));
                finalizeStream(handle, "success", null, null);
                return;
            }

            List<Message> messages = promptBuilder.build(handle.question, outcome, history, sessionSummary);
            Flux<ChatResponse> flux = llmGateway.stream(messages);
            Disposable subscription = flux.subscribe(
                    response -> onChunk(handle, response),
                    error -> {
                        log.warn("Chat stream failed for message {}: {}", handle.messageId, error.toString());
                        finalizeStream(handle, "failed", "模型生成失败: " + rootMessage(error), error);
                    },
                    () -> finalizeStream(handle, "success", null, null));
            handle.subscription = subscription;
            if (handle.finished.get() && subscription != null && !subscription.isDisposed()) {
                subscription.dispose();
            }
        } catch (ApiException e) {
            finalizeStream(handle, "failed", e.getMessage(), e);
        } catch (Exception e) {
            log.error("Chat stream failed unexpectedly for message {}", handle.messageId, e);
            finalizeStream(handle, "failed", "生成失败: " + rootMessage(e), e);
        }
    }

    private void onChunk(ChatStreamHandle handle, ChatResponse response) {
        if (handle.finished.get() || response == null) {
            return;
        }
        captureUsage(handle, response);
        String delta = null;
        if (response.getResult() != null && response.getResult().getOutput() != null) {
            delta = response.getResult().getOutput().getText();
        }
        if (delta == null || delta.isEmpty()) {
            return;
        }
        synchronized (handle.contentLock) {
            handle.content.append(delta);
        }
        if (handle.firstTokenMs < 0) {
            handle.firstTokenMs = System.currentTimeMillis() - handle.startMs;
        }
        try {
            sendEvent(handle, "delta", new ChatDtos.DeltaEvent(handle.messageId, delta));
        } catch (Exception e) {
            finalizeStream(handle, "cancelled", "客户端连接已中断", e);
        }
    }

    private void captureUsage(ChatStreamHandle handle, ChatResponse response) {
        if (response.getMetadata() == null) {
            return;
        }
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) {
            return;
        }
        if (usage.getPromptTokens() != null) {
            handle.promptTokens = usage.getPromptTokens();
        }
        if (usage.getCompletionTokens() != null) {
            handle.completionTokens = usage.getCompletionTokens();
        }
        if (usage.getTotalTokens() != null) {
            handle.totalTokens = usage.getTotalTokens();
        }
    }

    private void persistCitations(ChatStreamHandle handle) {
        try {
            ChatMessage update = new ChatMessage();
            update.setId(handle.messageId);
            JsonNode node = objectMapper.valueToTree(handle.citations);
            update.setCitations(node);
            update.setUpdatedAt(OffsetDateTime.now());
            messageMapper.updateById(update);
        } catch (Exception e) {
            log.warn("Failed to persist citations for message {}: {}", handle.messageId, e.toString());
        }
    }

    private void scheduleHeartbeat(ChatStreamHandle handle) {
        long period = props.getChat().getHeartbeatMs();
        if (period <= 0) {
            return;
        }
        handle.heartbeat = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (handle.finished.get()) {
                return;
            }
            try {
                handle.sendLock.lock();
                try {
                    handle.emitter.send(SseEmitter.event().comment("ping"));
                } finally {
                    handle.sendLock.unlock();
                }
            } catch (Exception e) {
                finalizeStream(handle, "cancelled", "心跳发送失败，客户端连接已断开", e);
            }
        }, period, period, TimeUnit.MILLISECONDS);
    }

    /**
     * Idempotent completion path shared by model completion, model error,
     * client disconnect, heartbeat failure and explicit cancel.
     */
    public void finalizeStream(ChatStreamHandle handle, String status, String errorMsg, Throwable error) {
        if (!handle.finished.compareAndSet(false, true)) {
            return;
        }
        if (handle.heartbeat != null) {
            handle.heartbeat.cancel(false);
        }
        Disposable subscription = handle.subscription;
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
        String content;
        synchronized (handle.contentLock) {
            content = handle.content.toString();
        }
        if ("success".equals(status) && content.isBlank()) {
            status = "failed";
            errorMsg = "模型未返回内容";
        }
        long totalMs = System.currentTimeMillis() - handle.startMs;
        Long firstTokenMs = handle.firstTokenMs >= 0 ? handle.firstTokenMs : null;
        if (errorMsg != null && errorMsg.length() > MAX_ERROR_MESSAGE) {
            errorMsg = errorMsg.substring(0, MAX_ERROR_MESSAGE);
        }
        try {
            ChatMessage update = new ChatMessage();
            update.setId(handle.messageId);
            update.setContent(content);
            update.setStatus(status);
            update.setCitations(objectMapper.valueToTree(handle.citations));
            update.setPromptTokens(handle.promptTokens);
            update.setCompletionTokens(handle.completionTokens);
            update.setTotalTokens(handle.totalTokens);
            update.setFirstTokenMs(firstTokenMs);
            update.setTotalMs(totalMs);
            update.setErrorMsg(errorMsg);
            update.setUpdatedAt(OffsetDateTime.now());
            messageMapper.updateById(update);
        } catch (Exception e) {
            log.error("Failed to persist final assistant message {}", handle.messageId, e);
        }
        try {
            if ("success".equals(status) && !content.isBlank()) {
                memoryService.append(handle.userId, handle.sessionId, "assistant", content);
                if (summaryService != null) {
                    summaryService.triggerIfNeeded(handle.sessionId);
                }
            }
        } finally {
            // Release the session slot only after the database row and Redis window
            // are consistent, so a follow-up request cannot load stale history.
            registry.remove(handle.messageId);
        }
        try {
            if ("failed".equals(status)) {
                sendRawEvent(handle, "error", new ChatDtos.ErrorEvent(handle.messageId, status,
                        errorMsg == null ? "生成失败" : errorMsg));
            } else if ("cancelled".equals(status)) {
                sendRawEvent(handle, "done", new ChatDtos.DoneEvent(handle.messageId, status,
                        handle.promptTokens, handle.completionTokens, handle.totalTokens,
                        firstTokenMs, totalMs, handle.refused));
            } else {
                sendRawEvent(handle, "done", new ChatDtos.DoneEvent(handle.messageId, status,
                        handle.promptTokens, handle.completionTokens, handle.totalTokens,
                        firstTokenMs, totalMs, handle.refused));
            }
        } catch (Exception sendError) {
            log.debug("Could not send final SSE event for message {}: {}", handle.messageId, sendError.toString());
        }
        try {
            handle.emitter.complete();
        } catch (Exception ignored) {
            // emitter may already be closed after a client disconnect
        }
    }

    public ChatDtos.CancelView cancel(Long userId, Long messageId) {
        ChatMessage message = messageMapper.selectById(messageId);
        if (message == null || !message.getUserId().equals(userId)) {
            throw ApiException.notFound("消息不存在");
        }
        if (cancelLocal(userId, messageId)) {
            ChatMessage latest = messageMapper.selectById(messageId);
            return new ChatDtos.CancelView(messageId, latest == null ? message.getStatus() : latest.getStatus());
        }
        // Stream may be owned by a peer instance: broadcast cancel over Redis Pub/Sub
        // and briefly poll DB so the caller observes the settled status.
        if ("generating".equals(message.getStatus())) {
            cancelBus.publishCancel(userId, messageId);
            for (int i = 0; i < 12; i++) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                ChatMessage polled = messageMapper.selectById(messageId);
                if (polled != null && !"generating".equals(polled.getStatus())) {
                    return new ChatDtos.CancelView(messageId, polled.getStatus());
                }
            }
        }
        ChatMessage latest = messageMapper.selectById(messageId);
        return new ChatDtos.CancelView(messageId, latest == null ? message.getStatus() : latest.getStatus());
    }

    boolean cancelLocal(Long userId, Long messageId) {
        ChatStreamHandle handle = registry.get(messageId);
        if (handle != null && handle.userId.equals(userId)) {
            finalizeStream(handle, "cancelled", "用户取消生成", null);
            return true;
        }
        return false;
    }

    private void sendEvent(ChatStreamHandle handle, String name, Object payload) {
        if (handle.finished.get()) {
            return;
        }
        sendRawEvent(handle, name, payload);
    }

    private void sendRawEvent(ChatStreamHandle handle, String name, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            handle.sendLock.lock();
            try {
                handle.emitter.send(SseEmitter.event().name(name).data(json, MediaType.TEXT_PLAIN));
            } finally {
                handle.sendLock.unlock();
            }
        } catch (IOException | IllegalStateException e) {
            // The connection is gone. Treat as cancel if not already finalized.
            finalizeStream(handle, "cancelled", "客户端连接已断开", e);
        }
    }

    private String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String message = t.getMessage();
        if (message == null || message.isBlank()) {
            return t.getClass().getSimpleName();
        }
        return message.length() > 300 ? message.substring(0, 300) : message;
    }
}
