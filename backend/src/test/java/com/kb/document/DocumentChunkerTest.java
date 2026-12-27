package com.kb.document;

import com.kb.config.KbProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentChunkerTest {

    private final TokenEstimator estimator = new TokenEstimator();
    private final KbProperties props = new KbProperties();
    private final DocumentChunker chunker = new DocumentChunker(estimator, props);

    @Test
    void markdownHeadingPathsAndCodeFences() {
        String md = """
                # 总览
                项目介绍。

                ## 安装
                执行步骤一。

                ```bash
                # 这一行不是标题
                echo hello
                ```

                ## 使用
                使用说明。
                """;
        List<DocumentChunker.ParentDraft> parents = chunker.chunk("md", md);
        assertThat(parents).hasSize(3);
        assertThat(parents.get(0).headingPath()).containsExactly("总览");
        assertThat(parents.get(1).headingPath()).containsExactly("总览", "安装");
        assertThat(parents.get(2).headingPath()).containsExactly("总览", "使用");
        assertThat(parents.get(1).content()).contains("# 这一行不是标题");
        assertThat(parents.get(1).headingPath()).doesNotContain("这一行不是标题");
        for (DocumentChunker.ParentDraft parent : parents) {
            assertThat(parent.tokenCount()).isEqualTo(estimator.estimate(parent.content()));
            assertThat(parent.children()).isNotEmpty();
            assertThat(parent.content()).startsWith(String.join(" > ", parent.headingPath()));
        }
    }

    @Test
    void longSectionProducesBoundedParentsAndOverlappingChildren() {
        StringBuilder sb = new StringBuilder("# 长章节\n\n");
        for (int i = 0; i < 80; i++) {
            sb.append("第").append(i).append("条说明：")
                    .append("这是用于测试父子切片与重叠窗口的较长中文内容。".repeat(2)).append("\n\n");
        }
        List<DocumentChunker.ParentDraft> parents = chunker.chunk("md", sb.toString());
        assertThat(parents.size()).isGreaterThan(1);
        int totalChildren = 0;
        for (DocumentChunker.ParentDraft parent : parents) {
            assertThat(parent.tokenCount()).isLessThanOrEqualTo(props.getDocument().getChunk().getParentMaxTokens());
            assertThat(parent.tokenCount()).isEqualTo(estimator.estimate(parent.content()));
            assertThat(parent.children()).isNotEmpty();
            for (DocumentChunker.ChildDraft child : parent.children()) {
                assertThat(child.tokenCount()).isLessThanOrEqualTo(props.getDocument().getChunk().getChildMaxTokens());
                assertThat(child.tokenCount()).isEqualTo(estimator.estimate(child.content()));
                assertThat(child.content()).startsWith("长章节\n");
                totalChildren++;
            }
            if (parent.children().size() >= 2) {
                boolean anyOverlap = false;
                for (int i = 1; i < parent.children().size(); i++) {
                    String prev = parent.children().get(i - 1).content().substring("长章节\n".length());
                    String next = parent.children().get(i).content().substring("长章节\n".length());
                    String[] prevLines = prev.split("\n");
                    String[] nextLines = next.split("\n");
                    if (prevLines.length > 0 && nextLines.length > 0
                            && prevLines[prevLines.length - 1].equals(nextLines[0])) {
                        anyOverlap = true;
                    }
                }
                assertThat(anyOverlap).as("neighbouring children should share context").isTrue();
            }
        }
        assertThat(totalChildren).isGreaterThan(parents.size());
    }

    @Test
    void txtFallsBackToParagraphModeWithoutHeadingPath() {
        String txt = "第一段内容，说明系统的默认端口是 8080。\n\n第二段内容，说明 Redis 保存近期对话窗口。\n\n第三段内容。";
        List<DocumentChunker.ParentDraft> parents = chunker.chunk("txt", txt);
        assertThat(parents).hasSize(1);
        assertThat(parents.get(0).headingPath()).isEmpty();
        assertThat(parents.get(0).children()).hasSize(1);
        assertThat(parents.get(0).content()).doesNotContain(" > ");
        assertThat(parents.get(0).content()).contains("第一段内容");
        assertThat(parents.get(0).tokenCount()).isEqualTo(estimator.estimate(parents.get(0).content()));
    }

    @Test
    void blankOrUnstructuredMarkdownStillWorks() {
        assertThat(chunker.chunk("md", "   \n\n  ")).isEmpty();
        List<DocumentChunker.ParentDraft> parents = chunker.chunk("md", "没有标题的普通段落。\n\n第二段。");
        assertThat(parents).hasSize(1);
        assertThat(parents.get(0).headingPath()).isEmpty();
    }

    @Test
    void oversizedSingleParagraphIsSplitWithinLimits() {
        String blob = "超长段落内容".repeat(700);
        List<DocumentChunker.ParentDraft> parents = chunker.chunk("txt", blob);
        assertThat(parents).isNotEmpty();
        for (DocumentChunker.ParentDraft parent : parents) {
            assertThat(parent.tokenCount()).isLessThanOrEqualTo(1200);
            for (DocumentChunker.ChildDraft child : parent.children()) {
                assertThat(child.tokenCount()).isLessThanOrEqualTo(350);
            }
        }
    }
}
