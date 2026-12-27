package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.document.TokenEstimator;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmbeddingServiceTest {

    private final KbProperties props = new KbProperties();
    private final EmbeddingModel model = mock(EmbeddingModel.class);
    private final EmbeddingService service = new EmbeddingService(model, props, new TokenEstimator());

    private void fastRetries() {
        props.getDocument().getEmbedding().setBackoffMillis(0);
        props.getDocument().getEmbedding().setMaxAttempts(3);
    }

    @Test
    void batchesBySizeAndValidatesDimensions() {
        props.getDocument().getEmbedding().setBatchSize(2);
        props.getDocument().getEmbedding().setMaxBatchTokens(100000);
        when(model.embed(anyList())).thenAnswer(inv -> {
            List<String> batch = inv.getArgument(0);
            return batch.stream().map(x -> new float[]{1f, 2f, 3f, 4f}).toList();
        });
        List<float[]> vectors = service.embedDocuments(List.of("a", "b", "c"), 4);
        assertThat(vectors).hasSize(3);
        verify(model, times(2)).embed(anyList());
    }

    @Test
    void splitsBatchWhenTokenBudgetWouldBeExceeded() {
        props.getDocument().getEmbedding().setBatchSize(32);
        props.getDocument().getEmbedding().setMaxBatchTokens(10);
        when(model.embed(anyList())).thenAnswer(inv -> {
            List<String> batch = inv.getArgument(0);
            return batch.stream().map(x -> new float[4]).toList();
        });
        service.embedDocuments(List.of("你好你好你好你好", "你好你好你好"), 4);
        verify(model, times(2)).embed(anyList());
    }

    @Test
    void rejectsWrongDimension() {
        when(model.embed(anyList())).thenReturn(List.of(new float[3]));
        assertThatThrownBy(() -> service.embedDocuments(List.of("a"), 4))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("维度");
    }

    @Test
    void retriesTransientFailuresWithBackoff() {
        fastRetries();
        when(model.embed(anyString()))
                .thenThrow(new TransientAiException("temporary"))
                .thenReturn(new float[]{1f, 2f, 3f, 4f});
        assertThat(service.embedQuery("q")).containsExactly(1f, 2f, 3f, 4f);
        verify(model, times(2)).embed("q");
    }

    @Test
    void doesNotRetryNonTransientOrClientErrors() {
        fastRetries();
        when(model.embed(anyString())).thenThrow(new NonTransientAiException("bad request"));
        assertThatThrownBy(() -> service.embedQuery("q")).isInstanceOf(NonTransientAiException.class);
        verify(model, times(1)).embed("q");

        HttpClientErrorException tooMany = HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS,
                "429", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
        HttpClientErrorException badRequest = HttpClientErrorException.create(HttpStatus.BAD_REQUEST,
                "400", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
        assertThat(EmbeddingService.isRetryable(tooMany)).isTrue();
        assertThat(EmbeddingService.isRetryable(badRequest)).isFalse();
        assertThat(EmbeddingService.isRetryable(new SocketTimeoutException())).isTrue();
        assertThat(EmbeddingService.isRetryable(new IllegalArgumentException())).isFalse();
    }
}
