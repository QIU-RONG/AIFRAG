package com.kb.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import com.kb.persistence.entity.ChatMessage;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.rag.model.DialogueMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Redis sliding window of recent dialogue. Keys include both user and session;
 * on a Redis miss the window is rebuilt from persisted messages.
 */
@Service
public class ChatMemoryService {

    private static final Logger log = LoggerFactory.getLogger(ChatMemoryService.class);
    private static final String KEY_PREFIX = "chat:window:";

    private final StringRedisTemplate redisTemplate;
    private final ChatMessageMapper messageMapper;
    private final ObjectMapper objectMapper;
    private final KbProperties props;

    public ChatMemoryService(StringRedisTemplate redisTemplate, ChatMessageMapper messageMapper,
                             ObjectMapper objectMapper, KbProperties props) {
        this.redisTemplate = redisTemplate;
        this.messageMapper = messageMapper;
        this.objectMapper = objectMapper;
        this.props = props;
    }

    public List<DialogueMessage> load(Long userId, Long sessionId) {
        String key = key(userId, sessionId);
        try {
            List<String> raw = redisTemplate.opsForList().range(key, 0, -1);
            if (raw != null && !raw.isEmpty()) {
                List<DialogueMessage> result = new ArrayList<>(raw.size());
                for (String item : raw) {
                    try {
                        result.add(objectMapper.readValue(item, DialogueMessage.class));
                    } catch (Exception ignored) {
                        // skip corrupt entry
                    }
                }
                if (!result.isEmpty()) {
                    return trim(result);
                }
            }
            List<DialogueMessage> fromDb = loadFromDb(sessionId);
            if (!fromDb.isEmpty()) {
                List<String> serialized = new ArrayList<>();
                for (DialogueMessage message : fromDb) {
                    serialized.add(objectMapper.writeValueAsString(message));
                }
                redisTemplate.opsForList().rightPushAll(key, serialized);
                trimKey(key);
            }
            return fromDb;
        } catch (Exception e) {
            log.warn("Redis chat window unavailable, falling back to DB: {}", e.toString());
            return loadFromDb(sessionId);
        }
    }

    public void append(Long userId, Long sessionId, String role, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        String key = key(userId, sessionId);
        try {
            String json = objectMapper.writeValueAsString(new DialogueMessage(role, content));
            redisTemplate.opsForList().rightPush(key, json);
            trimKey(key);
        } catch (Exception e) {
            log.warn("Failed to append chat window to Redis: {}", e.toString());
        }
    }

    private void trimKey(String key) {
        int window = Math.max(1, props.getChat().getWindowSize());
        redisTemplate.opsForList().trim(key, -window, -1);
        redisTemplate.expire(key, Duration.ofHours(Math.max(1, props.getChat().getMemoryTtlHours())));
    }

    private List<DialogueMessage> trim(List<DialogueMessage> messages) {
        int window = Math.max(1, props.getChat().getWindowSize());
        if (messages.size() <= window) {
            return messages;
        }
        return new ArrayList<>(messages.subList(messages.size() - window, messages.size()));
    }

    private List<DialogueMessage> loadFromDb(Long sessionId) {
        int window = Math.max(1, props.getChat().getWindowSize());
        List<ChatMessage> messages = messageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getSessionId, sessionId)
                .eq(ChatMessage::getStatus, "success")
                .in(ChatMessage::getRole, List.of("user", "assistant"))
                .orderByDesc(ChatMessage::getId)
                .last("LIMIT " + window));
        Collections.reverse(messages);
        List<DialogueMessage> result = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message.getContent() != null && !message.getContent().isBlank()) {
                result.add(new DialogueMessage(message.getRole(), message.getContent()));
            }
        }
        return result;
    }

    public String key(Long userId, Long sessionId) {
        return KEY_PREFIX + userId + ":" + sessionId;
    }
}
