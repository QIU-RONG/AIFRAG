package com.kb.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.common.ApiException;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.entity.ChatSession;
import com.kb.persistence.entity.KbSpace;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.ChatSessionMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.rag.model.Citation;
import com.kb.security.OwnershipService;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class ChatService {

    private static final TypeReference<List<Citation>> CITATION_LIST = new TypeReference<>() {
    };

    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final KbDocumentMapper documentMapper;
    private final OwnershipService ownershipService;
    private final ObjectMapper objectMapper;

    public ChatService(ChatSessionMapper sessionMapper, ChatMessageMapper messageMapper,
                       KbDocumentMapper documentMapper, OwnershipService ownershipService,
                       ObjectMapper objectMapper) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.documentMapper = documentMapper;
        this.ownershipService = ownershipService;
        this.objectMapper = objectMapper;
    }

    public List<ChatDtos.SessionView> listSessions(Long userId) {
        return sessionMapper.selectList(new LambdaQueryWrapper<ChatSession>()
                        .eq(ChatSession::getUserId, userId)
                        .orderByDesc(ChatSession::getUpdatedAt))
                .stream().map(this::toView).toList();
    }

    public ChatDtos.SessionView createSession(Long userId, ChatDtos.SessionRequest request) {
        List<Long> kbIds = request.kbIds() == null ? List.of() : request.kbIds();
        List<KbSpace> spaces = ownershipService.requireKbs(userId, kbIds);
        OffsetDateTime now = OffsetDateTime.now();
        ChatSession session = new ChatSession();
        session.setId(IdWorker.getId());
        session.setUserId(userId);
        String title = request.title() == null || request.title().isBlank() ? "新对话" : request.title().trim();
        session.setTitle(title);
        session.setKbIds(spaces.stream().map(KbSpace::getId).toArray(Long[]::new));
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        session.setDeleted(0);
        sessionMapper.insert(session);
        return toView(session);
    }

    public ChatDtos.SessionView updateSession(Long userId, Long sessionId, ChatDtos.SessionRequest request) {
        ChatSession session = ownershipService.requireSession(userId, sessionId);
        if (request.title() != null && !request.title().isBlank()) {
            session.setTitle(request.title().trim());
        }
        if (request.kbIds() != null) {
            List<KbSpace> spaces = ownershipService.requireKbs(userId, request.kbIds());
            session.setKbIds(spaces.stream().map(KbSpace::getId).toArray(Long[]::new));
        }
        session.setUpdatedAt(OffsetDateTime.now());
        sessionMapper.updateById(session);
        return toView(session);
    }

    public void deleteSession(Long userId, Long sessionId) {
        ownershipService.requireSession(userId, sessionId);
        sessionMapper.deleteById(sessionId);
    }

    public List<ChatDtos.MessageView> listMessages(Long userId, Long sessionId) {
        ownershipService.requireSession(userId, sessionId);
        List<ChatMessage> messages = messageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getSessionId, sessionId)
                .orderByAsc(ChatMessage::getId));
        Map<Long, Boolean> docActiveCache = new HashMap<>();
        List<ChatDtos.MessageView> views = new ArrayList<>();
        for (ChatMessage message : messages) {
            views.add(toMessageView(message, docActiveCache));
        }
        return views;
    }

    public ChatDtos.MessageView getMessage(Long userId, Long messageId) {
        ChatMessage message = messageMapper.selectById(messageId);
        if (message == null || !message.getUserId().equals(userId)) {
            throw ApiException.notFound("消息不存在");
        }
        return toMessageView(message, new HashMap<>());
    }

    public ChatDtos.MessageView toMessageView(ChatMessage message, Map<Long, Boolean> docActiveCache) {
        List<Citation> citations = parseCitations(message.getCitations());
        for (Citation citation : citations) {
            if (citation.getDocId() != null) {
                boolean active = docActiveCache.computeIfAbsent(citation.getDocId(), id -> documentMapper.selectById(id) != null);
                citation.setSourceDeleted(!active);
            }
        }
        return new ChatDtos.MessageView(
                message.getId(), message.getSessionId(), message.getRole(), message.getContent(),
                message.getStatus(), citations, message.getModel(), message.getPromptTokens(),
                message.getCompletionTokens(), message.getTotalTokens(), message.getFirstTokenMs(),
                message.getTotalMs(), message.getErrorMsg(), message.getCreatedAt(), message.getUpdatedAt());
    }

    private List<Citation> parseCitations(JsonNode node) {
        if (node == null || node.isNull() || !node.isArray()) {
            return List.of();
        }
        try {
            return objectMapper.convertValue(node, CITATION_LIST);
        } catch (Exception e) {
            return List.of();
        }
    }

    public ChatDtos.SessionView toView(ChatSession session) {
        List<Long> kbIds = session.getKbIds() == null ? List.of() : List.of(session.getKbIds());
        return new ChatDtos.SessionView(session.getId(), session.getTitle(), kbIds, session.getSummary(),
                session.getCreatedAt(), session.getUpdatedAt());
    }
}
