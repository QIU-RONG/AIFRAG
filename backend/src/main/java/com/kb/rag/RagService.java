package com.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.kb.common.ApiException;
import com.kb.common.KbMetrics;
import com.kb.config.KbProperties;
import com.kb.document.TokenEstimator;
import com.kb.persistence.entity.KbDocument;
import com.kb.persistence.entity.KbDocumentChunk;
import com.kb.persistence.entity.KbSpace;
import com.kb.persistence.mapper.KbDocumentChunkMapper;
import com.kb.persistence.mapper.KbDocumentMapper;
import com.kb.rag.model.ChunkCandidate;
import com.kb.rag.model.Citation;
import com.kb.rag.model.ContextPassage;
import com.kb.rag.model.DialogueMessage;
import com.kb.rag.model.RetrievalOutcome;
import com.kb.security.OwnershipService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The single RAG orchestration entry point:
 * rewrite -> hybrid recall -> rerank -> parent dedupe -> evidence judge -> prompt data.
 */
@Service
public class RagService {

    private static final Logger log = LoggerFactory.getLogger(RagService.class);
    private final QueryRewriter queryRewriter;
    private final KeywordExtractor keywordExtractor;
    private final EmbeddingService embeddingService;
    private final HybridRetriever hybridRetriever;
    private final RerankService rerankService;
    private final EvidenceJudge evidenceJudge;
    private final PromptBuilder promptBuilder;
    private final KbDocumentChunkMapper chunkMapper;
    private final KbDocumentMapper documentMapper;
    private final OwnershipService ownershipService;
    private final TokenEstimator estimator;
    private final KbProperties props;
    private final KbMetrics metrics;

    public RagService(QueryRewriter queryRewriter, KeywordExtractor keywordExtractor,
                      EmbeddingService embeddingService, HybridRetriever hybridRetriever,
                      RerankService rerankService, EvidenceJudge evidenceJudge,
                      PromptBuilder promptBuilder, KbDocumentChunkMapper chunkMapper,
                      KbDocumentMapper documentMapper, OwnershipService ownershipService,
                      TokenEstimator estimator, KbProperties props) {
        this(queryRewriter, keywordExtractor, embeddingService, hybridRetriever, rerankService,
                evidenceJudge, promptBuilder, chunkMapper, documentMapper, ownershipService,
                estimator, props, KbMetrics.noop());
    }

    @Autowired
    public RagService(QueryRewriter queryRewriter, KeywordExtractor keywordExtractor,
                      EmbeddingService embeddingService, HybridRetriever hybridRetriever,
                      RerankService rerankService, EvidenceJudge evidenceJudge,
                      PromptBuilder promptBuilder, KbDocumentChunkMapper chunkMapper,
                      KbDocumentMapper documentMapper, OwnershipService ownershipService,
                      TokenEstimator estimator, KbProperties props, KbMetrics metrics) {
        this.queryRewriter = queryRewriter;
        this.keywordExtractor = keywordExtractor;
        this.embeddingService = embeddingService;
        this.hybridRetriever = hybridRetriever;
        this.rerankService = rerankService;
        this.evidenceJudge = evidenceJudge;
        this.promptBuilder = promptBuilder;
        this.chunkMapper = chunkMapper;
        this.documentMapper = documentMapper;
        this.ownershipService = ownershipService;
        this.estimator = estimator;
        this.props = props;
        this.metrics = metrics == null ? KbMetrics.noop() : metrics;
    }

    public RetrievalOutcome retrieve(Long userId, String question, List<DialogueMessage> history,
                                     Long[] kbIds, String modeOverride) {
        return retrieve(userId, question, history, null, kbIds, modeOverride);
    }

    public RetrievalOutcome retrieve(Long userId, String question, List<DialogueMessage> history,
                                     String sessionSummary, Long[] kbIds, String modeOverride) {
        long start = System.currentTimeMillis();
        List<KbSpace> spaces = ownershipService.requireQueryableKbs(userId,
                kbIds == null ? List.of() : Arrays.asList(kbIds));
        Long[] validKbIds = spaces.stream().map(KbSpace::getId).toArray(Long[]::new);

        String requestedMode = (modeOverride == null || modeOverride.isBlank())
                ? props.getRag().getRetrievalMode() : modeOverride.trim().toLowerCase();
        if (!Set.of("vector", "hybrid", "hybrid-rerank").contains(requestedMode)) {
            throw ApiException.badRequest("不支持的检索模式: " + modeOverride);
        }
        boolean vectorOnly = "vector".equals(requestedMode);
        boolean rerankRequested = "hybrid-rerank".equals(requestedMode);

        String rewritten = queryRewriter.rewrite(question, history == null ? List.of() : history, sessionSummary);
        List<String> keywords = vectorOnly ? List.of() : keywordExtractor.extract(rewritten);

        float[] queryVector = embeddingService.embedQuery(rewritten);
        if (queryVector == null || queryVector.length != props.getAi().getEmbeddingDim()) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Embedding 维度与配置不一致: 期望 " + props.getAi().getEmbeddingDim()
                            + "，实际 " + (queryVector == null ? 0 : queryVector.length));
        }

        String retrievalMode = vectorOnly || keywords.isEmpty() ? "vector" : "hybrid";
        List<ChunkCandidate> candidates = new ArrayList<>(hybridRetriever.retrieve(
                retrievalMode, queryVector, keywords, validKbIds));

        boolean rerankApplied = false;
        if (rerankRequested) {
            rerankApplied = rerankService.apply(rewritten, candidates);
        }
        String effectiveMode = vectorOnly || retrievalMode.equals("vector") ? "vector"
                : (rerankApplied ? "hybrid-rerank" : "hybrid");

        // Parent dedupe: top candidates that all point to the same parent only consume one slot.
        List<ChunkCandidate> deduped = new ArrayList<>();
        Set<Long> seenParents = new HashSet<>();
        int maxParents = Math.max(1, props.getRag().getMaxParents());
        for (ChunkCandidate candidate : candidates) {
            long key = candidate.getParentChunkId() != null ? candidate.getParentChunkId() : candidate.getChunkId();
            if (seenParents.add(key)) {
                deduped.add(candidate);
                if (deduped.size() >= maxParents) {
                    break;
                }
            }
        }

        String evidenceMode = props.getRag().getEvidence().getMode().toLowerCase();
        if ("rerank".equals(evidenceMode) && !rerankApplied) {
            evidenceMode = "hybrid";
        }
        boolean sufficient = evidenceJudge.isSufficient(deduped, evidenceMode, props.getRag().getEvidence());

        RetrievalOutcome outcome = new RetrievalOutcome();
        outcome.setOriginalQuestion(question);
        outcome.setRewrittenQuery(rewritten);
        outcome.setKeywords(keywords);
        outcome.setRequestedMode(requestedMode);
        outcome.setEffectiveMode(effectiveMode);
        outcome.setEvidenceMode(evidenceMode);
        outcome.setRerankApplied(rerankApplied);
        outcome.setCandidates(candidates);
        outcome.setDedupedCandidates(deduped);

        if (!sufficient) {
            outcome.setRefused(true);
            outcome.setRefusalReason(candidates.isEmpty() ? "no_candidates" : "evidence_below_threshold");
            long elapsed = System.currentTimeMillis() - start;
            outcome.setRetrievalMs(elapsed);
            metrics.recordRetrieval(effectiveMode, true, outcome.getRefusalReason(), elapsed);
            return outcome;
        }

        List<Long> parentIds = deduped.stream()
                .map(c -> c.getParentChunkId() != null ? c.getParentChunkId() : c.getChunkId())
                .distinct().toList();
        Map<Long, KbDocumentChunk> parentMap = parentIds.isEmpty() ? Map.of()
                : chunkMapper.selectParentsByIds(parentIds).stream()
                .collect(Collectors.toMap(KbDocumentChunk::getId, Function.identity(), (a, b) -> a));
        List<Long> docIds = deduped.stream().map(ChunkCandidate::getDocId).distinct().toList();
        Map<Long, KbDocument> docMap = docIds.isEmpty() ? Map.of()
                : documentMapper.selectByIds(docIds).stream()
                .collect(Collectors.toMap(KbDocument::getId, Function.identity(), (a, b) -> a));

        int promptBudget = props.getRag().getPromptTokenBudget();
        int reserved = promptBuilder.estimateBaseTokens(question);
        int contextBudget = Math.min(props.getRag().getContextTokenBudget(), promptBudget - reserved);
        int remaining = Math.max(0, contextBudget);
        int perRefOverhead = 12;
        int index = 0;
        for (ChunkCandidate candidate : deduped) {
            if (outcome.getPassages().size() >= maxParents) {
                break;
            }
            KbDocument doc = docMap.get(candidate.getDocId());
            if (doc == null) {
                continue;
            }
            long parentKey = candidate.getParentChunkId() != null ? candidate.getParentChunkId() : candidate.getChunkId();
            KbDocumentChunk parent = parentMap.get(parentKey);
            String content = parent != null ? parent.getContent() : candidate.getContent();
            int available = remaining - perRefOverhead;
            if (available <= 0) {
                break;
            }
            int tokens = estimator.estimate(content);
            if (tokens > available) {
                content = estimator.truncateToTokens(content, available);
                if (content.isBlank()) {
                    break;
                }
                tokens = estimator.estimate(content);
            }
            remaining -= tokens + perRefOverhead;
            index++;
            List<String> headingPath = headingPath(candidate.getMetadata());
            if (headingPath.isEmpty() && parent != null) {
                headingPath = headingPath(parent.getMetadata());
            }
            outcome.getPassages().add(new ContextPassage(index, doc.getId(), doc.getFileName(), headingPath,
                    content, tokens));
            outcome.getCitations().add(citation(index, candidate, doc, parent, headingPath, keywords, rewritten));
        }

        if (outcome.getPassages().isEmpty()) {
            outcome.setRefused(true);
            outcome.setRefusalReason("context_budget_exceeded");
            outcome.getCitations().clear();
        }
        long elapsed = System.currentTimeMillis() - start;
        outcome.setRetrievalMs(elapsed);
        metrics.recordRetrieval(effectiveMode, outcome.isRefused(), outcome.getRefusalReason(), elapsed);
        return outcome;
    }

    private Citation citation(int index, ChunkCandidate candidate, KbDocument doc,
                              KbDocumentChunk parent, List<String> headingPath,
                              List<String> keywords, String query) {
        Citation citation = new Citation();
        citation.setIndex(index);
        citation.setDocId(doc.getId());
        citation.setKbId(candidate.getKbId());
        citation.setDocName(doc.getFileName());
        citation.setChunkId(candidate.getChunkId());
        citation.setParentChunkId(parent != null ? parent.getId() : candidate.getParentChunkId());
        citation.setExcerpt(ExcerptBuilder.build(
                candidate.getContent(), keywords, query, props.getRag().getCitationExcerptChars()));
        citation.setHeadingPath(new ArrayList<>(headingPath));
        citation.setParentTokenCount(parent != null ? parent.getTokenCount() : estimator.estimate(candidate.getContent()));
        citation.setVecScore(candidate.getVecScore());
        citation.setKwScore(candidate.getKwScore());
        citation.setRrfScore(candidate.getRrfScore());
        citation.setRerankScore(candidate.getRerankScore());
        return citation;
    }

    private List<String> headingPath(JsonNode metadata) {
        if (metadata == null) {
            return List.of();
        }
        JsonNode node = metadata.get("headingPath");
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> path = new ArrayList<>();
        for (JsonNode item : node) {
            if (item.isTextual()) {
                path.add(item.asText());
            }
        }
        return path;
    }
}
