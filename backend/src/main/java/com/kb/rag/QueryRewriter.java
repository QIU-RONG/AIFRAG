package com.kb.rag;

import com.kb.config.KbProperties;
import com.kb.rag.model.DialogueMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns a follow-up question into a standalone retrieval query using recent
 * conversation. Any failure falls back to the original question.
 */
@Component
public class QueryRewriter {

    private static final Logger log = LoggerFactory.getLogger(QueryRewriter.class);
    private static final Pattern PREFIX = Pattern.compile("^(改写后的(检索语句|问题)|检索语句|改写)[：:]\\s*");
    private static final String SYSTEM = """
            你负责把多轮对话中的最新问题改写为一条独立的、可检索的语句。
            只输出改写后的语句本身，不要回答问题，不要解释，不要加引号或前缀。
            必须保留专有名词、类名、方法名、配置项、报错码的原文写法，最多 100 字。
            """;

    private final LlmGateway llmGateway;
    private final KbProperties props;

    public QueryRewriter(LlmGateway llmGateway, KbProperties props) {
        this.llmGateway = llmGateway;
        this.props = props;
    }

    public String rewrite(String question, List<DialogueMessage> history) {
        return rewrite(question, history, null);
    }

    public String rewrite(String question, List<DialogueMessage> history, String sessionSummary) {
        boolean hasHistory = history != null && !history.isEmpty();
        boolean hasSummary = sessionSummary != null && !sessionSummary.isBlank();
        if (!props.getRag().isRewriteEnabled() || (!hasHistory && !hasSummary)) {
            return question;
        }
        try {
            StringBuilder prompt = new StringBuilder();
            if (hasSummary) {
                String trimmedSummary = sessionSummary.trim();
                if (trimmedSummary.length() > 600) {
                    trimmedSummary = trimmedSummary.substring(0, 600) + "…";
                }
                prompt.append("早期对话摘要：\n").append(trimmedSummary).append("\n\n");
            }
            if (hasHistory) {
                prompt.append("近期对话历史：\n");
                int start = Math.max(0, history.size() - 8);
                for (DialogueMessage message : history.subList(start, history.size())) {
                    String content = message.content() == null ? "" : message.content();
                    if (content.length() > 800) {
                        content = content.substring(0, 800) + "…";
                    }
                    prompt.append("user".equals(message.role()) ? "用户：" : "助手：")
                            .append(content).append('\n');
                }
            }
            prompt.append("\n当前问题：").append(question);
            String rewritten = LlmText.stripThinkAndFences(llmGateway.complete(SYSTEM, prompt.toString()));
            rewritten = PREFIX.matcher(rewritten).replaceFirst("").trim();
            int newline = rewritten.indexOf('\n');
            if (newline > 0) {
                rewritten = rewritten.substring(0, newline).trim();
            }
            if (rewritten.isBlank()) {
                return question;
            }
            return rewritten.length() > 500 ? rewritten.substring(0, 500) : rewritten;
        } catch (Exception e) {
            log.warn("Query rewrite failed, falling back to original question: {}", e.toString());
            return question;
        }
    }
}
