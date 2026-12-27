package com.kb.chat;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active streams by assistant message id and enforces one active
 * generation per session.
 */
@Component
public class ChatStreamRegistry {

    private final ConcurrentHashMap<Long, ChatStreamHandle> byMessageId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> activeBySession = new ConcurrentHashMap<>();

    public boolean register(ChatStreamHandle handle) {
        if (activeBySession.putIfAbsent(handle.sessionId, handle.messageId) != null) {
            return false;
        }
        byMessageId.put(handle.messageId, handle);
        return true;
    }

    public ChatStreamHandle get(Long messageId) {
        return byMessageId.get(messageId);
    }

    public boolean hasActive(Long sessionId) {
        return activeBySession.containsKey(sessionId);
    }

    public ChatStreamHandle remove(Long messageId) {
        ChatStreamHandle handle = byMessageId.remove(messageId);
        if (handle != null) {
            activeBySession.remove(handle.sessionId, handle.messageId);
        }
        return handle;
    }
}
