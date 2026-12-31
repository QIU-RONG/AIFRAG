package com.kb.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.function.BiConsumer;

/**
 * Cross-instance SSE cancellation bus over Redis Pub/Sub. When a cancel request
 * lands on an instance that does not own the live {@link ChatStreamHandle}, it
 * publishes "{userId}:{messageId}" so the owning instance terminates the stream.
 */
@Component
public class ChatCancelBus {

    public static final String CHANNEL = "kb:chat:cancel";
    private static final Logger log = LoggerFactory.getLogger(ChatCancelBus.class);

    private final StringRedisTemplate redisTemplate;
    private volatile BiConsumer<Long, Long> localCancelHandler;

    @Autowired
    public ChatCancelBus(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public static ChatCancelBus noop() {
        return new ChatCancelBus(null);
    }

    public void registerLocalHandler(BiConsumer<Long, Long> handler) {
        this.localCancelHandler = handler;
    }

    public void publishCancel(Long userId, Long messageId) {
        if (userId == null || messageId == null || redisTemplate == null) {
            return;
        }
        try {
            redisTemplate.convertAndSend(CHANNEL, userId + ":" + messageId);
        } catch (Exception e) {
            log.warn("Failed to publish cross-instance cancel for message {}: {}", messageId, e.toString());
        }
    }

    public void onCancelMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return;
        }
        int sep = payload.indexOf(':');
        if (sep <= 0 || sep >= payload.length() - 1) {
            return;
        }
        try {
            Long userId = Long.parseLong(payload.substring(0, sep).trim());
            Long messageId = Long.parseLong(payload.substring(sep + 1).trim());
            BiConsumer<Long, Long> handler = this.localCancelHandler;
            if (handler != null) {
                handler.accept(userId, messageId);
            }
        } catch (NumberFormatException e) {
            log.debug("Ignoring malformed cancel payload: {}", payload);
        }
    }
}
