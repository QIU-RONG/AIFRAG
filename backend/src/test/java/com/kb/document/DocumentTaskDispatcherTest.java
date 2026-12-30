package com.kb.document;

import com.kb.config.KbProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Deterministic tests for the bounded document worker pool: queue rejection must
 * leave the document resubmittable, duplicate submissions must be ignored while
 * in flight, and a wedged worker must be interrupted by the watchdog.
 */
class DocumentTaskDispatcherTest {

    private final DocumentProcessingService processing = mock(DocumentProcessingService.class);
    private DocumentTaskDispatcher dispatcher;

    private KbProperties props(int queueCapacity, int timeoutSeconds) {
        KbProperties props = new KbProperties();
        props.getDocument().setWorkerCoreSize(1);
        props.getDocument().setWorkerMaxSize(1);
        props.getDocument().setWorkerQueueCapacity(queueCapacity);
        props.getDocument().setWorkerTimeoutSeconds(timeoutSeconds);
        return props;
    }

    @AfterEach
    void tearDown() {
        if (dispatcher != null) {
            dispatcher.shutdown();
        }
    }

    @Test
    void duplicateSubmitIsIgnoredAndRejectedDocumentCanBeResubmitted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (invocation.getArgument(0).equals(1L)) {
                started.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(processing).process(anyLong());

        dispatcher = new DocumentTaskDispatcher(processing, props(1, 30));

        dispatcher.submit(1L);
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        dispatcher.submit(1L); // already in flight -> ignored
        dispatcher.submit(2L); // fills the single queue slot
        dispatcher.submit(3L); // queue full -> rejected, document stays pending

        Thread.sleep(300);
        verify(processing, never()).process(3L);

        release.countDown();
        verify(processing, times(1)).process(1L);
        verify(processing, timeout(5000)).process(2L);
        verify(processing, never()).process(3L);

        // Recovery later resubmits the rejected document; it must not be lost.
        dispatcher.submit(3L);
        verify(processing, timeout(5000)).process(3L);
        verify(processing, times(1)).process(3L);
    }

    @Test
    void watchdogInterruptsWorkerThatExceedsTimeout() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicBoolean wasInterrupted = new AtomicBoolean(false);
        doAnswer(invocation -> {
            if (invocation.getArgument(0).equals(1L)) {
                started.countDown();
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    wasInterrupted.set(true);
                    interrupted.countDown();
                }
            }
            return null;
        }).when(processing).process(anyLong());

        dispatcher = new DocumentTaskDispatcher(processing, props(1, 1));
        dispatcher.submit(1L);

        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(wasInterrupted).isTrue();
    }
}
