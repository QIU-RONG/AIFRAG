package com.kb.chat;

import com.kb.rag.model.Citation;
import com.kb.rag.model.DialogueMessage;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Mutable state of one in-flight SSE answer. Kept out of the controller so a
 * disconnect, an explicit cancel and the model completion all converge on the
 * same idempotent finalizer.
 */
public final class ChatStreamHandle {
    public final Long messageId;
    public final Long userId;
    public final Long sessionId;
    public final String question;
    public final SseEmitter emitter;
    public final long startMs;
    public final StringBuilder content = new StringBuilder();
    public final AtomicBoolean finished = new AtomicBoolean(false);
    public final ReentrantLock sendLock = new ReentrantLock();
    public final Object contentLock = new Object();
    public volatile Disposable subscription;
    public volatile Future<?> heartbeat;
    public volatile long firstTokenMs = -1;
    public volatile List<Citation> citations = List.of();
    public volatile boolean refused;
    public volatile Integer promptTokens;
    public volatile Integer completionTokens;
    public volatile Integer totalTokens;
    /** Dialogue window loaded before the current messages were inserted. */
    public volatile List<DialogueMessage> history = List.of();

    public ChatStreamHandle(Long messageId, Long userId, Long sessionId, String question,
                            SseEmitter emitter, long startMs) {
        this.messageId = messageId;
        this.userId = userId;
        this.sessionId = sessionId;
        this.question = question;
        this.emitter = emitter;
        this.startMs = startMs;
    }
}
