package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.rag.model.ChunkCandidate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceJudgeTest {

    private final EvidenceJudge judge = new EvidenceJudge();
    private final KbProperties.Rag.Evidence cfg = new KbProperties.Rag.Evidence();

    private ChunkCandidate candidate(Double vec, Double kw, Integer kwRank, Double rrf, Double rerank) {
        ChunkCandidate c = new ChunkCandidate();
        c.setChunkId(1L);
        c.setVecScore(vec);
        c.setKwScore(kw);
        c.setKwRank(kwRank);
        c.setRrfScore(rrf);
        c.setRerankScore(rerank);
        return c;
    }

    @Test
    void vectorAndKeywordEvidenceEachUseTheirOwnThresholdInHybridPolicy() {
        ChunkCandidate vectorHit = candidate(0.75, 0.0, null, 0.016, null);
        assertThat(judge.isSufficient(List.of(vectorHit), "vector", cfg)).isTrue();
        assertThat(judge.isSufficient(List.of(vectorHit), "hybrid", cfg)).isTrue();

        ChunkCandidate weakVector = candidate(0.20, 0.0, null, 0.016, null);
        assertThat(judge.isSufficient(List.of(weakVector), "vector", cfg)).isFalse();
        assertThat(judge.isSufficient(List.of(weakVector), "hybrid", cfg)).isFalse();
        assertThat(judge.isSufficient(List.of(weakVector), "rrf", cfg)).isTrue();

        ChunkCandidate keywordOnly = candidate(0.10, 0.30, 1, 0.032, null);
        assertThat(judge.isSufficient(List.of(keywordOnly), "vector", cfg)).isFalse();
        assertThat(judge.isSufficient(List.of(keywordOnly), "hybrid", cfg)).isTrue();

        ChunkCandidate noisyKeyword = candidate(0.10, 0.001, 1, 0.032, null);
        assertThat(judge.isSufficient(List.of(noisyKeyword), "hybrid", cfg)).isFalse();
    }

    @Test
    void rerankAndNoneModes() {
        ChunkCandidate weak = candidate(0.1, 0.0, null, 0.01, 0.42);
        assertThat(judge.isSufficient(List.of(weak), "rerank", cfg)).isTrue();
        assertThat(judge.isSufficient(List.of(weak), "none", cfg)).isTrue();
        assertThat(judge.isSufficient(List.of(), "none", cfg)).isFalse();
        assertThat(judge.isSufficient(List.of(candidate(0.1, 0.0, null, 0.01, 0.05)), "rerank", cfg)).isFalse();
    }
}
