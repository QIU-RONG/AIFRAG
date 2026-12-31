package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.rag.model.DialogueMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QueryRewriterTest {

    private final KbProperties props = new KbProperties();
    private final LlmGateway gateway = mock(LlmGateway.class);
    private final QueryRewriter rewriter = new QueryRewriter(gateway, props);

    @Test
    void firstTurnUsesOriginalQuestionWithoutLlm() {
        assertThat(rewriter.rewrite("原始问题", List.of())).isEqualTo("原始问题");
        assertThat(rewriter.rewrite("原始问题", null)).isEqualTo("原始问题");
        verifyNoInteractions(gateway);
    }

    @Test
    void stripsReasoningFencesAndLabel() {
        when(gateway.complete(anyString(), anyString()))
                .thenReturn("<think>hidden</think>\n```text\n改写：它需要重试几次？\n```");
        String rewritten = rewriter.rewrite("它需要重试几次？",
                List.of(new DialogueMessage("user", "ERR_AIFRAG_4021 是什么错误？"),
                        new DialogueMessage("assistant", "需要重试。")));
        assertThat(rewritten).isEqualTo("它需要重试几次？");
    }

    @Test
    void llmFailureAndDisabledSwitchFallBackToOriginal() {
        when(gateway.complete(anyString(), anyString())).thenThrow(new RuntimeException("timeout"));
        assertThat(rewriter.rewrite("原问题", List.of(new DialogueMessage("user", "历史")))).isEqualTo("原问题");

        props.getRag().setRewriteEnabled(false);
        LlmGateway second = mock(LlmGateway.class);
        QueryRewriter disabled = new QueryRewriter(second, props);
        assertThat(disabled.rewrite("原问题", List.of(new DialogueMessage("user", "历史")))).isEqualTo("原问题");
        verifyNoInteractions(second);
    }

    @Test
    void includesSessionSummaryWhenRewritingFollowUp() {
        when(gateway.complete(anyString(), anyString())).thenReturn("KB_JWT_SECRET 的最小长度是多少？");
        String rewritten = rewriter.rewrite(
                "它的最小长度是多少？",
                List.of(),
                "早期对话讨论了 JWT 配置项 KB_JWT_SECRET。");

        assertThat(rewritten).isEqualTo("KB_JWT_SECRET 的最小长度是多少？");
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway).complete(anyString(), promptCaptor.capture());
        assertThat(promptCaptor.getValue()).contains("早期对话摘要：", "KB_JWT_SECRET");
    }
}
