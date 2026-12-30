package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.rag.model.ChunkCandidate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrieverTest {

    private KbDocumentChunkMapper chunkMapper;
    private KbProperties props;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        chunkMapper = mock(KbDocumentChunkMapper.class);
        props = new KbProperties();
        retriever = new HybridRetriever(chunkMapper, props);
        when(chunkMapper.vectorExtensionVersion()).thenReturn("0.8.7");
        when(chunkMapper.hybridSearch(anyString(), any(), anyList(), anyDouble(), anyInt(), anyInt(), anyInt()))
                .thenReturn(List.of());
        when(chunkMapper.vectorSearch(anyString(), any(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of());
    }

    @Test
    void hybridModePassesDeduplicatedKeywordsAndSetsWordSimilarityThreshold() {
        float[] vec = new float[]{0.1f, 0.2f};
        Long[] kbIds = new Long[]{10L};

        retriever.retrieve("hybrid", vec, Arrays.asList(" ERR_4021 ", "", null, "EmbeddingService", "ERR_4021"), kbIds);

        verify(chunkMapper).setConfig("hnsw.ef_search", "100");
        verify(chunkMapper).setConfig("hnsw.iterative_scan", "relaxed_order");
        verify(chunkMapper).setConfig("pg_trgm.word_similarity_threshold",
                String.valueOf(props.getRag().getPgTrgmThreshold()));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> kwCaptor = ArgumentCaptor.forClass(List.class);
        verify(chunkMapper).hybridSearch(eq("[0.1,0.2]"), eq(kbIds), kwCaptor.capture(),
                eq(0.0), eq(20), eq(20), eq(15));
        assertThat(kwCaptor.getValue()).containsExactly("ERR_4021", "EmbeddingService");
        verify(chunkMapper, never()).vectorSearch(anyString(), any(), anyDouble(), anyInt(), anyInt());
    }

    @Test
    void blankKeywordsOrVectorModeFallBackToVectorSearch() {
        float[] vec = new float[]{0.5f};
        Long[] kbIds = new Long[]{10L};

        retriever.retrieve("hybrid", vec, Arrays.asList("  ", null), kbIds);
        retriever.retrieve("vector", vec, List.of("ERR_4021"), kbIds);

        verify(chunkMapper, never()).hybridSearch(anyString(), any(), anyList(), anyDouble(), anyInt(), anyInt(), anyInt());
        verify(chunkMapper, org.mockito.Mockito.times(2))
                .vectorSearch(eq("[0.5]"), eq(kbIds), eq(0.0), eq(20), eq(15));
    }

    @Test
    void singleKeywordOverloadDelegatesToMultiKeywordSearch() {
        ChunkCandidate expected = new ChunkCandidate();
        expected.setChunkId(99L);
        when(chunkMapper.hybridSearch(anyString(), any(), anyList(), anyDouble(), anyInt(), anyInt(), anyInt()))
                .thenReturn(List.of(expected));

        List<ChunkCandidate> result = retriever.retrieve("hybrid", new float[]{1.0f}, "ERR_4021", new Long[]{1L});

        assertThat(result).containsExactly(expected);
        verify(chunkMapper).hybridSearch(eq("[1.0]"), eq(new Long[]{1L}), eq(List.of("ERR_4021")),
                eq(0.0), eq(20), eq(20), eq(15));
    }
}
