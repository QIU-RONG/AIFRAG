package com.kb.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import com.kb.rag.model.ChunkCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Optional HTTP reranker (Cohere/Jina/BGE-Reranker style JSON protocol).
 * Disabled unless a URL is configured. Any failure keeps the RRF order.
 */
@Service
public class RerankService {

    private static final Logger log = LoggerFactory.getLogger(RerankService.class);

    private final KbProperties props;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final AtomicBoolean missingUrlWarned = new AtomicBoolean(false);

    public RerankService(KbProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(5000, Math.max(500, props.getRag().getRerank().getTimeoutMillis())));
        factory.setReadTimeout(Math.max(500, props.getRag().getRerank().getTimeoutMillis()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public boolean isConfigured() {
        KbProperties.Rag.Rerank cfg = props.getRag().getRerank();
        return cfg.getUrl() != null && !cfg.getUrl().isBlank();
    }

    /**
     * Reorders the candidates in place by rerank score. Returns false when rerank
     * was not applied (not configured or request failed).
     */
    public boolean apply(String query, List<ChunkCandidate> candidates) {
        KbProperties.Rag.Rerank cfg = props.getRag().getRerank();
        if (candidates == null || candidates.isEmpty()) {
            return false;
        }
        if (!isConfigured()) {
            if (missingUrlWarned.compareAndSet(false, true)) {
                log.warn("Rerank requested but kb.rag.rerank.url is not configured; keeping RRF order");
            }
            return false;
        }
        try {
            List<String> documents = candidates.stream().map(ChunkCandidate::getContent).toList();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", cfg.getModel());
            body.put("query", query);
            body.put("documents", documents);
            body.put("top_n", Math.max(1, Math.min(cfg.getTopN(), documents.size())));

            RestClient.RequestBodySpec request = restClient.post()
                    .uri(cfg.getUrl())
                    .contentType(MediaType.APPLICATION_JSON);
            if (cfg.getApiKey() != null && !cfg.getApiKey().isBlank()) {
                request = request.header("Authorization", "Bearer " + cfg.getApiKey());
            }
            String response = request.body(body).retrieve().body(String.class);
            JsonNode root = objectMapper.readTree(response == null ? "{}" : response);
            JsonNode results = root.has("results") ? root.get("results") : root.get("data");
            if (results == null || !results.isArray()) {
                log.warn("Rerank response had no results array");
                return false;
            }
            record Scored(int index, double score) {
            }
            List<Scored> scored = new ArrayList<>();
            for (JsonNode item : results) {
                int index = item.path("index").asInt(-1);
                double score = item.has("relevance_score") ? item.path("relevance_score").asDouble()
                        : item.path("score").asDouble(Double.NaN);
                if (index >= 0 && index < candidates.size() && !Double.isNaN(score)) {
                    scored.add(new Scored(index, score));
                }
            }
            if (scored.isEmpty()) {
                return false;
            }
            scored.sort(Comparator.comparingDouble(Scored::score).reversed().thenComparingInt(Scored::index));
            List<ChunkCandidate> reordered = new ArrayList<>(candidates.size());
            boolean[] used = new boolean[candidates.size()];
            int rank = 1;
            for (Scored s : scored) {
                if (used[s.index()]) {
                    continue;
                }
                used[s.index()] = true;
                ChunkCandidate candidate = candidates.get(s.index());
                candidate.setRerankScore(s.score());
                candidate.setRerankRank(rank++);
                reordered.add(candidate);
            }
            for (int i = 0; i < candidates.size(); i++) {
                if (!used[i]) {
                    reordered.add(candidates.get(i));
                }
            }
            candidates.clear();
            candidates.addAll(reordered);
            return true;
        } catch (Exception e) {
            log.warn("Rerank failed, keeping RRF order: {}", e.toString());
            return false;
        }
    }
}
