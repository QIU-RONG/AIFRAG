package com.kb.chat;

import com.kb.common.DistributedLockService;
import com.kb.config.KbProperties;
import com.kb.document.DocumentRecoveryService;
import com.kb.document.DocumentTaskDispatcher;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MultiInstanceCoordinationTest {

    @Test
    void registryEnforcesCrossInstanceSessionExclusivityViaSharedLock() {
        // Two independent registry instances sharing one lock service simulate 2 JVM replicas
        DistributedLockService sharedLock = DistributedLockService.localOnly();
        ChatStreamRegistry instanceA = new ChatStreamRegistry(sharedLock, Duration.ofSeconds(60));
        ChatStreamRegistry instanceB = new ChatStreamRegistry(sharedLock, Duration.ofSeconds(60));

        ChatStreamHandle h1 = new ChatStreamHandle(101L, 1L, 50L, "q1", new SseEmitter(), System.currentTimeMillis());
        ChatStreamHandle h2 = new ChatStreamHandle(102L, 1L, 50L, "q2", new SseEmitter(), System.currentTimeMillis());

        assertThat(instanceA.register(h1)).isTrue();
        assertThat(instanceB.hasActive(50L)).isTrue();
        assertThat(instanceB.register(h2)).isFalse();

        // Once instance A finishes and removes handle, instance B can accept the next turn
        instanceA.remove(101L);
        assertThat(instanceB.hasActive(50L)).isFalse();
        assertThat(instanceB.register(h2)).isTrue();
        instanceB.remove(102L);
    }

    @Test
    void cancelBusPublishesAndDispatchesCrossInstanceCancelPayload() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ChatCancelBus bus = new ChatCancelBus(redis);
        AtomicReference<String> received = new AtomicReference<>();
        bus.registerLocalHandler((userId, msgId) -> received.set(userId + "->" + msgId));

        bus.publishCancel(7L, 999L);
        verify(redis).convertAndSend(ChatCancelBus.CHANNEL, "7:999");

        bus.onCancelMessage("7:999");
        assertThat(received.get()).isEqualTo("7->999");

        // Malformed payload is ignored safely
        received.set(null);
        bus.onCancelMessage("invalid-payload");
        assertThat(received.get()).isNull();
    }

    @Test
    void recoveryServiceSkipsWhenPeerHoldsDistributedLockAndRespectsStartupFlag() {
        KbDocumentMapper docMapper = mock(KbDocumentMapper.class);
        ChatMessageMapper msgMapper = mock(ChatMessageMapper.class);
        DocumentTaskDispatcher dispatcher = mock(DocumentTaskDispatcher.class);
        DistributedLockService lock = mock(DistributedLockService.class);
        KbProperties props = new KbProperties();

        when(lock.tryLock(any(), any(), any())).thenReturn(false);
        DocumentRecoveryService recovery = new DocumentRecoveryService(docMapper, msgMapper, dispatcher, props, lock);
        recovery.recover(true);
        verify(msgMapper, never()).markGeneratingFailed(any(), any());
        verify(docMapper, never()).listStalePending(any(), any(int.class));

        // When startupFailGeneratingMessages is false (rolling restart), startup skips failing peer streams
        when(lock.tryLock(any(), any(), any())).thenReturn(true);
        props.getDocument().setStartupFailGeneratingMessages(false);
        recovery.recover(true);
        verify(msgMapper, never()).markGeneratingFailed(any(), any());
    }
}
