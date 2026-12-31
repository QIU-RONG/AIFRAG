package com.kb.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExcerptBuilderTest {

    @Test
    void returnsFullTextWhenWithinLimit() {
        String text = "短文本不需要截断";
        assertThat(ExcerptBuilder.build(text, List.of("截断"), "短文本", 220)).isEqualTo(text);
    }

    @Test
    void centersAroundKeywordInTailOfLongChunk() {
        String content = """
                配置项默认值 > JWT 与模型
                未设置 KB_JWT_SECRET 时，服务会为本次进程生成随机临时 JWT 签名密钥，重启后旧 token 失效 【F35】。
                环境变量 KB_CHAT_REASONING_EFFORT 设为 none 可以关闭 Qwen/Ollama 的思考模式 【F36】。
                KB_EVAL_ENABLED 默认是 false；只有设为 true 才启用 /api/eval/retrieve 评测接口 【F37】。
                KB_TOMCAT_BASEDIR 的默认值是 ./data/tomcat，用于把 multipart 临时目录放在应用可控目录下 【F38】。
                KB_RETRIEVAL_MODE 默认值是 hybrid，支持 vector、hybrid、hybrid-rerank 三种取值 【F39】。
                """;

        String excerpt = ExcerptBuilder.build(content, List.of("KB_TOMCAT_BASEDIR"), "KB_TOMCAT_BASEDIR 的默认值是什么？", 220);

        assertThat(excerpt.length()).isLessThanOrEqualTo(220);
        assertThat(excerpt).contains("KB_TOMCAT_BASEDIR").contains("【F38】");
        assertThat(excerpt).startsWith("…");
    }

    @Test
    void fallsBackToQueryTermWhenKeywordsAreEmpty() {
        String prefix = "这是一段用于铺垫背景的常规说明文字，介绍系统模块划分和基础约定。".repeat(8);
        String target = "\n工作线程看门狗从任务开始执行起计时，超时将中断线程。";
        String suffix = "\n" + "后续补充了常规运维注意事项与日志排查建议。".repeat(4);

        String excerpt = ExcerptBuilder.build(prefix + target + suffix, List.of(), "看门狗从什么时候开始计时？", 120);

        assertThat(excerpt.length()).isLessThanOrEqualTo(120);
        assertThat(excerpt).contains("看门狗");
    }

    @Test
    void fallsBackToPrefixWhenNoTermsMatchAndPreservesSurrogatePairs() {
        String content = "A".repeat(18) + "😀" + "B".repeat(40);
        String excerpt = ExcerptBuilder.build(content, List.of("NOT_FOUND"), "unrelated", 20);

        assertThat(excerpt.length()).isLessThanOrEqualTo(20);
        assertThat(excerpt).endsWith("…");
        assertThat(Character.isHighSurrogate(excerpt.charAt(excerpt.length() - 2))).isFalse();
    }
}
