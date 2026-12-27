package com.kb.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KeywordExtractorTest {

    private final KbProperties props = new KbProperties();
    private final LlmGateway gateway = mock(LlmGateway.class);
    private final KeywordExtractor extractor = new KeywordExtractor(gateway, props, new ObjectMapper());

    @Test
    void heuristicFindsConfigKeyClassNameAndErrorCode() {
        assertThat(extractor.extract("配置 spring.datasource.url 后报错 NullPointerException，错误码 ERR_AIFRAG_4021 怎么排查？"))
                .containsExactlyInAnyOrder("spring.datasource.url", "NullPointerException", "ERR_AIFRAG_4021");
        verifyNoInteractions(gateway);
    }

    @Test
    void heuristicReturnsEmptyForPlainLanguageQuestion() {
        assertThat(extractor.extract("红烧肉怎么做才好吃？")).isEmpty();
        assertThat(extractor.extract("   ")).isEmpty();
        assertThat(extractor.extract("请解释 `application.yml` 与 `RRF` 的关系"))
                .contains("application.yml", "RRF");
    }

    @Test
    void llmModeParsesJsonAndStripsReasoning() {
        props.getRag().setKeywordExtractionMode("llm");
        when(gateway.complete(anyString(), anyString()))
                .thenReturn("<think>some reasoning</think>\n```json\n[\"Spring AI\", \"RRF\", \"extra\", \"ignored\"]\n```");
        assertThat(extractor.extract("Spring AI 的 RRF 怎么实现")).containsExactly("Spring AI", "RRF", "extra");
    }

    @Test
    void llmFailureFallsBackToHeuristic() {
        props.getRag().setKeywordExtractionMode("llm");
        when(gateway.complete(anyString(), anyString())).thenReturn("not a json array");
        assertThat(extractor.extract("NullPointerException 怎么处理")).contains("NullPointerException");

        KbProperties disabled = new KbProperties();
        disabled.getRag().setKeywordExtractionEnabled(false);
        LlmGateway second = mock(LlmGateway.class);
        KeywordExtractor off = new KeywordExtractor(second, disabled, new ObjectMapper());
        assertThat(off.extract("NullPointerException")).isEmpty();
        verifyNoInteractions(second);
    }
}
