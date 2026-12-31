package com.kb.chat;

import com.kb.common.DistributedLockService;
import com.kb.config.KbProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active streams by assistant message id on this instance and enforces
 * cluster-wide single active generation per session via {@link DistributedLockService}.
 */
@Component
public class ChatStreamRegistry {

    private static final String SESSION_LOCK_PREFIX = "kb:lock:chat:session:";

    private final ConcurrentHashMap<Long, ChatStreamHandle> byMessageId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> activeBySession = new ConcurrentHashMap<>();
    private final DistributedLockService lockService;
    private final Duration sessionLockTtl;

    public ChatStreamRegistry() {
        this(DistributedLockService.localOnly(), Duration.ofMinutes(6));
    }

    @Autowired
    public ChatStreamRegistry(DistributedLockService lockService, KbProperties props) {
        this(lockService, Duration.ofMillis(Math.max(120_000L, props.getChat().getSseTimeoutMs() + 30_000L)));
    }

    ChatStreamRegistry(DistributedLockService lockService, Duration sessionLockTtl) {
        this.lockService = lockService == null ? DistributedLockService.localOnly() : lockService;
        this.sessionLockTtl = sessionLockTtl;
    }

    public boolean register(ChatStreamHandle handle) {
        if (activeBySession.putIfAbsent(handle.sessionId, handle.messageId) != null) {
            return false;
        }
        String lockKey = sessionLockKey(handle.sessionId);
        String token = String.valueOf(handle.messageId);
        if (!lockService.tryLock(lockKey, token, sessionLockTtl)) {
            activeBySession.remove(handle.sessionId, handle.messageId);
            return false;
        }
        byMessageId.put(handle.messageId, handle);
        return true;
    }

    public ChatStreamHandle get(Long messageId) {
        return byMessageId.get(messageId);
    }

    public boolean hasActive(Long sessionId) {
        if (activeBySession.containsKey(sessionId)) {
            return true;
        }
        return lockService.isLocked(sessionLockKey(sessionId));
    }

    public ChatStreamHandle remove(Long messageId) {
        ChatStreamHandle handle = byMessageId.remove(messageId);
        if (handle != null) {
            activeBySession.remove(handle.sessionId, handle.messageId);
            lockService.unlock(sessionLockKey(handle.sessionId), String.valueOf(handle.messageId));
        }
        return handle;
    }

    static String sessionLockKey(Long sessionId) {
        return SESSION_LOCK_PREFIX + sessionId;
    }
}
