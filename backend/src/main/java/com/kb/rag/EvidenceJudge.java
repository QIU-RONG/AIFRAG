package com.kb.rag;

import com.kb.rag.model.ChunkCandidate;
import com.kb.config.KbProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Final refusal is judged on a single score family. Vector, trigram, RRF and
 * rerank scores are never mixed; the threshold for the chosen family must be
 * calibrated on the evaluation set.
 */
@Component
public class EvidenceJudge {

    public boolean isSufficient(List<ChunkCandidate> candidates, String mode,
                                KbProperties.Rag.Evidence cfg) {
        if (candidates == null || candidates.isEmpty()) {
            return false;
        }
        String normalized = mode == null ? "none" : mode.toLowerCase();
        return switch (normalized) {
            case "none" -> true;
            case "vector" -> candidates.stream().anyMatch(
                    c -> c.getVecScore() != null && c.getVecScore() >= cfg.getVectorThreshold());
            case "rrf" -> candidates.stream().anyMatch(
                    c -> c.getRrfScore() != null && c.getRrfScore() >= cfg.getRrfThreshold());
            case "rerank" -> candidates.stream().anyMatch(
                    c -> c.getRerankScore() != null && c.getRerankScore() >= cfg.getRerankThreshold());
            // Fallback policy when no reranker is configured: vector evidence OR keyword
            // evidence, each against its own threshold. Raw scores are never combined.
            case "hybrid" -> candidates.stream().anyMatch(
                    c -> (c.getVecScore() != null && c.getVecScore() >= cfg.getVectorThreshold())
                            || (c.getKwRank() != null && c.getKwScore() != null
                            && c.getKwScore() >= cfg.getKeywordThreshold()));
            default -> throw new IllegalArgumentException("Unknown evidence mode: " + mode);
        };
    }
}
