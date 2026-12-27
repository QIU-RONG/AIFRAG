package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.document.TokenEstimator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

/**
 * Embedding calls are deliberately outside any database transaction and are
 * retried a bounded number of times with exponential backoff for transient
 * failures (timeouts, 429, 5xx). Dimensions are always validated.
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    private final EmbeddingModel embeddingModel;
    private final KbProperties props;
    private final TokenEstimator tokenEstimator;

    public EmbeddingService(EmbeddingModel embeddingModel, KbProperties props, TokenEstimator tokenEstimator) {
        this.embeddingModel = embeddingModel;
        this.props = props;
        this.tokenEstimator = tokenEstimator;
    }

    public float[] embedQuery(String text) {
        return withRetry(() -> embeddingModel.embed(text));
    }

    public List<float[]> embedDocuments(List<String> texts, int expectedDim) {
        List<float[]> result = new ArrayList<>(texts.size());
        KbProperties.Document.Embedding cfg = props.getDocument().getEmbedding();
        int batchSize = Math.max(1, cfg.getBatchSize());
        int maxBatchTokens = Math.max(1, cfg.getMaxBatchTokens());

        int i = 0;
        while (i < texts.size()) {
            List<String> batch = new ArrayList<>();
            int batchTokens = 0;
            while (i < texts.size() && batch.size() < batchSize) {
                String text = texts.get(i);
                int tokens = tokenEstimator.estimate(text);
                if (!batch.isEmpty() && batchTokens + tokens > maxBatchTokens) {
                    break;
                }
                batch.add(text);
                batchTokens += tokens;
                i++;
            }
            List<float[]> vectors = withRetry(() -> embeddingModel.embed(batch));
            if (vectors.size() != batch.size()) {
                throw new IllegalStateException("Embedding 返回数量与请求不一致");
            }
            for (float[] vector : vectors) {
                if (vector == null || vector.length != expectedDim) {
                    throw new IllegalStateException("Embedding 维度不匹配: 期望 " + expectedDim
                            + "，实际 " + (vector == null ? 0 : vector.length));
                }
            }
            result.addAll(vectors);
        }
        return result;
    }

    private <T> T withRetry(java.util.function.Supplier<T> call) {
        KbProperties.Document.Embedding cfg = props.getDocument().getEmbedding();
        int maxAttempts = Math.max(1, cfg.getMaxAttempts());
        long backoff = Math.max(0, cfg.getBackoffMillis());
        RuntimeException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                last = e;
                if (attempt >= maxAttempts || !isRetryable(e)) {
                    throw e;
                }
                long delay = backoff * (1L << (attempt - 1));
                log.warn("Embedding call failed (attempt {}/{}): {}; retrying in {} ms",
                        attempt, maxAttempts, rootMessage(e), delay);
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Embedding 重试被中断", interrupted);
                }
            }
        }
        throw last == null ? new IllegalStateException("Embedding 调用失败") : last;
    }

    /**
     * 4xx other than 429 are not retried; timeouts, IO errors, 429, 5xx and Spring AI
     * transient exceptions are.
     */
    static boolean isRetryable(Throwable error) {
        Throwable t = error;
        while (t != null) {
            if (t instanceof NonTransientAiException) {
                return false;
            }
            if (t instanceof TransientAiException) {
                return true;
            }
            if (t instanceof RestClientResponseException r) {
                int status = r.getStatusCode().value();
                return status == 429 || status >= 500;
            }
            if (t instanceof WebClientResponseException w) {
                int status = w.getStatusCode().value();
                return status == 429 || status >= 500;
            }
            if (t instanceof SocketTimeoutException || t instanceof ConnectException
                    || t instanceof TimeoutException || t instanceof ResourceAccessException
                    || t instanceof IOException) {
                return true;
            }
            t = t.getCause() == t ? null : t.getCause();
        }
        return false;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String message = t.getMessage();
        if (message == null) {
            return t.getClass().getSimpleName();
        }
        return message.length() > 240 ? message.substring(0, 240) : message;
    }
}
