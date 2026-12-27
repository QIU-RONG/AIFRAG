package com.kb.document;

import com.kb.config.KbProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Set;

/**
 * Bounded document worker pool. Rejections are not fatal: the document stays in
 * "pending" and the recovery scanner resubmits it later.
 */
@Component
public class DocumentTaskDispatcher {

    private static final Logger log = LoggerFactory.getLogger(DocumentTaskDispatcher.class);

    private final DocumentProcessingService processingService;
    private final ThreadPoolTaskExecutor executor;
    private final ScheduledExecutorService watchdog;
    private final long workerTimeoutSeconds;
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    public DocumentTaskDispatcher(DocumentProcessingService processingService, KbProperties props) {
        this.processingService = processingService;
        KbProperties.Document cfg = props.getDocument();
        this.workerTimeoutSeconds = Math.max(1, cfg.getWorkerTimeoutSeconds());

        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(Math.max(1, cfg.getWorkerCoreSize()));
        pool.setMaxPoolSize(Math.max(cfg.getWorkerCoreSize(), cfg.getWorkerMaxSize()));
        pool.setQueueCapacity(Math.max(1, cfg.getWorkerQueueCapacity()));
        RejectedExecutionHandler rejected = new ThreadPoolExecutor.AbortPolicy();
        pool.setRejectedExecutionHandler(rejected);
        pool.setThreadNamePrefix("doc-worker-");
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(20);
        pool.initialize();
        this.executor = pool;
        this.watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "doc-watchdog");
            t.setDaemon(true);
            return t;
        });
    }

    public void submit(Long docId) {
        // Recovery scans and pending resubmits may race with an upload; a doc must
        // have at most one queued/running submission at a time.
        if (!inFlight.add(docId)) {
            return;
        }
        AtomicReference<ScheduledFuture<?>> watchdogFuture = new AtomicReference<>();
        FutureTask<Void> task = new FutureTask<>(() -> {
            processingService.process(docId);
            return null;
        }) {
            @Override
            public void run() {
                if (isDone()) {
                    return;
                }
                watchdogFuture.set(watchdog.schedule(() -> {
                    if (!isDone()) {
                        log.warn("Document {} processing exceeded {}s; interrupting worker",
                                docId, workerTimeoutSeconds);
                        cancel(true);
                    }
                }, workerTimeoutSeconds, TimeUnit.SECONDS));
                super.run();
            }

            @Override
            protected void done() {
                ScheduledFuture<?> scheduled = watchdogFuture.get();
                if (scheduled != null) {
                    scheduled.cancel(false);
                }
                inFlight.remove(docId);
            }
        };
        try {
            executor.execute(task);
        } catch (TaskRejectedException e) {
            inFlight.remove(docId);
            log.warn("Document queue is full, doc {} stays pending for recovery", docId);
        }
    }

    @PreDestroy
    public void shutdown() {
        watchdog.shutdownNow();
        executor.shutdown();
    }
}
