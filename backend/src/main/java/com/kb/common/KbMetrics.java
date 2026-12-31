package com.kb.common;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Domain-level Micrometer metrics for RAG retrieval and document ingestion.
 */
@Component
public class KbMetrics {

    private final MeterRegistry registry;

    @Autowired
    public KbMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this(registryProvider.getIfAvailable(SimpleMeterRegistry::new));
    }

    public KbMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public static KbMetrics noop() {
        return new KbMetrics(new SimpleMeterRegistry());
    }

    public void recordRetrieval(String mode, boolean refused, String refusalReason, long durationMs) {
        if (registry == null) {
            return;
        }
        String safeMode = normalizeTag(mode, "unknown");
        String outcome = refused ? "refused" : "answered";
        String reason = refused ? normalizeTag(refusalReason, "unknown") : "none";
        Timer.builder("aifrag.rag.retrieval.duration")
                .description("RAG retrieval latency")
                .tag("mode", safeMode)
                .tag("outcome", outcome)
                .register(registry)
                .record(Math.max(0L, durationMs), TimeUnit.MILLISECONDS);
        Counter.builder("aifrag.rag.retrieval.total")
                .description("RAG retrieval count by mode and outcome")
                .tag("mode", safeMode)
                .tag("outcome", outcome)
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    public void recordDocumentParse(String fileExt, boolean success, int chunkCount, long durationMs) {
        if (registry == null) {
            return;
        }
        String safeExt = normalizeTag(fileExt, "unknown");
        String status = success ? "success" : "failed";
        Timer.builder("aifrag.document.parse.duration")
                .description("Document parsing, chunking, and embedding duration")
                .tag("ext", safeExt)
                .tag("status", status)
                .register(registry)
                .record(Math.max(0L, durationMs), TimeUnit.MILLISECONDS);
        Counter.builder("aifrag.document.parse.total")
                .description("Document parse executions by extension and outcome")
                .tag("ext", safeExt)
                .tag("status", status)
                .register(registry)
                .increment();
        if (success && chunkCount > 0) {
            Counter.builder("aifrag.document.chunks.created")
                    .description("Total document chunks indexed")
                    .tag("ext", safeExt)
                    .register(registry)
                    .increment(chunkCount);
        }
    }

    private String normalizeTag(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim().toLowerCase();
    }
}
