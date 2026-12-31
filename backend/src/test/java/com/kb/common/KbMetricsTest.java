package com.kb.common;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KbMetricsTest {

    @Test
    void recordsRetrievalAndDocumentMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        KbMetrics metrics = new KbMetrics(registry);

        metrics.recordRetrieval("hybrid", false, null, 57L);
        metrics.recordRetrieval("hybrid", true, "evidence_below_threshold", 42L);
        metrics.recordDocumentParse("pdf", true, 18, 950L);
        metrics.recordDocumentParse("docx", false, 0, 120L);

        assertThat(registry.get("aifrag.rag.retrieval.total")
                .tag("mode", "hybrid").tag("outcome", "answered").tag("reason", "none")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aifrag.rag.retrieval.total")
                .tag("mode", "hybrid").tag("outcome", "refused").tag("reason", "evidence_below_threshold")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aifrag.rag.retrieval.duration")
                .tag("mode", "hybrid").tag("outcome", "answered")
                .timer().count()).isEqualTo(1L);

        assertThat(registry.get("aifrag.document.parse.total")
                .tag("ext", "pdf").tag("status", "success")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("aifrag.document.chunks.created")
                .tag("ext", "pdf")
                .counter().count()).isEqualTo(18.0);
        assertThat(registry.get("aifrag.document.parse.total")
                .tag("ext", "docx").tag("status", "failed")
                .counter().count()).isEqualTo(1.0);
    }
}
