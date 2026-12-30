package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.typehandler.PgVectorTypeHandler;
import com.kb.rag.model.ChunkCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Executes vector or hybrid recall in one read-only transaction. Session-local
 * pgvector and pg_trgm settings are set with set_config(..., true) so they never
 * leak to other requests.
 */
@Service
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    private final KbDocumentChunkMapper chunkMapper;
    private final KbProperties props;
    private final ReentrantLock versionCheckLock = new ReentrantLock();
    private volatile Boolean iterativeScanSupported;

    public HybridRetriever(KbDocumentChunkMapper chunkMapper, KbProperties props) {
        this.chunkMapper = chunkMapper;
        this.props = props;
    }

    @Transactional(readOnly = true)
    public List<ChunkCandidate> retrieve(String mode, float[] queryVector, String keywordText, Long[] kbIds) {
        List<String> keywords = (keywordText == null || keywordText.isBlank()) ? List.of() : List.of(keywordText);
        return retrieve(mode, queryVector, keywords, kbIds);
    }

    @Transactional(readOnly = true)
    public List<ChunkCandidate> retrieve(String mode, float[] queryVector, List<String> keywords, Long[] kbIds) {
        KbProperties.Rag rag = props.getRag();
        int efSearch = Math.max(1, Math.min(1000, rag.getHnswEfSearch()));
        chunkMapper.setConfig("hnsw.ef_search", String.valueOf(efSearch));
        if (supportsIterativeScan()) {
            chunkMapper.setConfig("hnsw.iterative_scan", "relaxed_order");
        }
        chunkMapper.setConfig("pg_trgm.word_similarity_threshold", String.valueOf(rag.getPgTrgmThreshold()));

        String queryVectorLiteral = PgVectorTypeHandler.toLiteral(queryVector);
        List<String> cleanKeywords = normalizeKeywords(keywords);
        if ("vector".equalsIgnoreCase(mode) || cleanKeywords.isEmpty()) {
            return chunkMapper.vectorSearch(queryVectorLiteral, kbIds, rag.getVectorMinScore(),
                    rag.getVectorTopK(), rag.getFusionTopK());
        }
        return chunkMapper.hybridSearch(queryVectorLiteral, kbIds, cleanKeywords, rag.getVectorMinScore(),
                rag.getVectorTopK(), rag.getKeywordTopK(), rag.getFusionTopK());
    }

    private List<String> normalizeKeywords(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String keyword : keywords) {
            if (keyword != null) {
                String trimmed = keyword.trim();
                if (!trimmed.isEmpty()) {
                    seen.add(trimmed);
                }
            }
        }
        return new ArrayList<>(seen);
    }

    private boolean supportsIterativeScan() {
        Boolean cached = iterativeScanSupported;
        if (cached != null) {
            return cached;
        }
        versionCheckLock.lock();
        try {
            if (iterativeScanSupported != null) {
                return iterativeScanSupported;
            }
            boolean supported = false;
            try {
                String version = chunkMapper.vectorExtensionVersion();
                supported = version != null && versionAtLeast(version, 0, 8, 0);
                if (supported) {
                    log.info("pgvector {} detected: hnsw.iterative_scan=relaxed_order enabled", version);
                } else {
                    log.warn("pgvector {} is older than 0.8.0: hnsw.iterative_scan is skipped. "
                            + "Filtered HNSW recall may be lower; upgrade to 0.8.0+.", version);
                }
            } catch (Exception e) {
                log.warn("Could not determine pgvector version: {}", e.toString());
            }
            iterativeScanSupported = supported;
            return supported;
        } finally {
            versionCheckLock.unlock();
        }
    }

    public static boolean versionAtLeast(String version, int major, int minor, int patch) {
        String[] parts = version.trim().split("[^0-9]+");
        int[] got = new int[3];
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                got[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                got[i] = 0;
            }
        }
        if (got[0] != major) {
            return got[0] > major;
        }
        if (got[1] != minor) {
            return got[1] > minor;
        }
        return got[2] >= patch;
    }
}
