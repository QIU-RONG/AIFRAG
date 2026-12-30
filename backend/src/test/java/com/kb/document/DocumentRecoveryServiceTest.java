package com.kb.document;

import com.kb.config.KbProperties;
import com.kb.persistence.mapper.ChatMessageMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Recovery policy tests: startup additionally marks interrupted chat generations
 * as failed; periodic scans only requeue documents. A task selected by multiple
 * queries must be submitted once, and a failed scan must not escape the scheduler.
 */
class DocumentRecoveryServiceTest {

    private final KbDocumentMapper documents = mock(KbDocumentMapper.class);
    private final ChatMessageMapper messages = mock(ChatMessageMapper.class);
    private final DocumentTaskDispatcher dispatcher = mock(DocumentTaskDispatcher.class);
    private DocumentRecoveryService recovery;

    @BeforeEach
    void setUp() {
        KbProperties props = new KbProperties();
        props.getDocument().setMaxRetries(3);
        props.getDocument().setStaleTaskTimeoutSeconds(300);
        props.getDocument().setRetryBackoffSeconds(30);
        props.getDocument().setPendingResubmitDelaySeconds(10);
        recovery = new DocumentRecoveryService(documents, messages, dispatcher, props);
    }

    @Test
    void startupMarksInterruptedMessagesAndSubmitsDeduplicatedRecoverySet() {
        when(messages.markGeneratingFailed(anyString(), any())).thenReturn(2);
        when(documents.recoverStaleParsing(eq(3), any(), any(), anyString())).thenReturn(List.of(11L, 12L));
        when(documents.requeueRetryableFailures(eq(3), any(), any())).thenReturn(List.of(12L, 13L));
        when(documents.listStalePending(any(), eq(100))).thenReturn(List.of(13L, 14L));

        recovery.recover(true);

        ArgumentCaptor<OffsetDateTime> staleDeadline = ArgumentCaptor.forClass(OffsetDateTime.class);
        ArgumentCaptor<OffsetDateTime> retryDeadline = ArgumentCaptor.forClass(OffsetDateTime.class);
        ArgumentCaptor<OffsetDateTime> pendingBefore = ArgumentCaptor.forClass(OffsetDateTime.class);
        ArgumentCaptor<OffsetDateTime> chatNow = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(documents).recoverStaleParsing(eq(3), staleDeadline.capture(), any(), eq("解析任务超时，已自动恢复"));
        verify(documents).requeueRetryableFailures(eq(3), retryDeadline.capture(), any());
        verify(documents).listStalePending(pendingBefore.capture(), eq(100));
        verify(messages).markGeneratingFailed(eq("服务重启，生成已中断"), chatNow.capture());

        OffsetDateTime now = chatNow.getValue();
        assertThat(staleDeadline.getValue()).isCloseTo(now.minusSeconds(300), within(2, ChronoUnit.SECONDS));
        assertThat(retryDeadline.getValue()).isCloseTo(now.minusSeconds(30), within(2, ChronoUnit.SECONDS));
        assertThat(pendingBefore.getValue()).isCloseTo(now.minusSeconds(10), within(2, ChronoUnit.SECONDS));

        verify(dispatcher).submit(11L);
        verify(dispatcher).submit(12L);
        verify(dispatcher).submit(13L);
        verify(dispatcher).submit(14L);
        verifyNoMoreInteractions(dispatcher);
    }

    @Test
    void periodicScanRecoversDocumentsButDoesNotTouchChatMessages() {
        when(documents.recoverStaleParsing(anyInt(), any(), any(), anyString())).thenReturn(List.of());
        when(documents.requeueRetryableFailures(anyInt(), any(), any())).thenReturn(List.of());
        when(documents.listStalePending(any(), anyInt())).thenReturn(List.of(21L));

        recovery.recover(false);

        verify(messages, never()).markGeneratingFailed(any(), any());
        verify(dispatcher).submit(21L);
        verifyNoMoreInteractions(dispatcher);
    }

    @Test
    void mapperFailureIsContainedSoTheNextScanCanRetry() {
        when(documents.recoverStaleParsing(anyInt(), any(), any(), anyString()))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> recovery.recover(true)).doesNotThrowAnyException();
        verifyNoInteractions(dispatcher);
    }
}
