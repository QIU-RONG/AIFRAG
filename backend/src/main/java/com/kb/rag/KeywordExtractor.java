package com.kb.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts keyword phrases for the pg_trgm branch. This branch targets proper
 * nouns, class names, code symbols and error codes; it is not a general
 * Chinese full-text search replacement.
 */
@Component
public class KeywordExtractor {

    private static final Logger log = LoggerFactory.getLogger(KeywordExtractor.class);
    private static final Pattern BACKTICK = Pattern.compile("`([^`\\n]{2,80})`");
    private static final Pattern QUOTED = Pattern.compile("[“\"']([^”\"'\\n]{2,60})[”\"']");
    private static final Pattern QUALIFIED = Pattern.compile("(?<![A-Za-z0-9_])(?:[A-Za-z_$][\\w$]*)(?:[.#:/][A-Za-z0-9_$]+)+(?![A-Za-z0-9_])");
    private static final Pattern SNAKE = Pattern.compile("\\b[A-Za-z][A-Za-z0-9]*_[A-Za-z0-9_]+\\b");
    private static final Pattern CAMEL = Pattern.compile("\\b(?:[a-z]+(?:[A-Z][a-z0-9]+)+|[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]+)+)\\b");
    private static final Pattern EXCEPTION = Pattern.compile("\\b[A-Za-z0-9_]+(?:Exception|Error)\\b");
    private static final Pattern ACRONYM_OR_CODE = Pattern.compile("\\b(?:[A-Z][A-Z0-9]{1,}|[A-Z]+[-_][A-Z0-9_-]+|0x[0-9a-fA-F]+)\\b");
    private static final Pattern CODE_DASH = Pattern.compile("\\b[A-Z]{2,}[_-][0-9A-Za-z_-]+\\b");
    private static final String SYSTEM = """
            从下面的问题中抽取最适合数据库关键词召回的 1~3 个关键短语。
            优先专有名词、类名、方法名、配置项、代码符号和报错码；保留原文写法，不要翻译，不要扩写。
            没有明确关键词时返回空数组。只输出 JSON 字符串数组，例如 ["NullPointerException","ERR_4021"]。
            """;
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final LlmGateway llmGateway;
    private final KbProperties props;
    private final ObjectMapper objectMapper;

    public KeywordExtractor(LlmGateway llmGateway, KbProperties props, ObjectMapper objectMapper) {
        this.llmGateway = llmGateway;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    public List<String> extract(String query) {
        if (!props.getRag().isKeywordExtractionEnabled() || query == null || query.isBlank()) {
            return List.of();
        }
        if ("llm".equalsIgnoreCase(props.getRag().getKeywordExtractionMode())) {
            List<String> viaLlm = extractWithLlm(query);
            if (!viaLlm.isEmpty()) {
                return viaLlm;
            }
        }
        return heuristic(query);
    }

    private List<String> extractWithLlm(String query) {
        try {
            String raw = LlmText.stripThinkAndFences(llmGateway.complete(SYSTEM, query));
            int left = raw.indexOf('[');
            int right = raw.lastIndexOf(']');
            if (left < 0 || right < left) {
                return List.of();
            }
            List<String> parsed = objectMapper.readValue(raw.substring(left, right + 1), STRING_LIST);
            return normalize(parsed);
        } catch (Exception e) {
            log.warn("LLM keyword extraction failed, falling back to heuristic: {}", e.toString());
            return List.of();
        }
    }

    public List<String> heuristic(String query) {
        Map<String, String> found = new LinkedHashMap<>();
        Map<String, Integer> scores = new LinkedHashMap<>();
        collect(BACKTICK, query, found, scores, 5);
        collect(QUOTED, query, found, scores, 4);
        collect(QUALIFIED, query, found, scores, 4);
        collect(EXCEPTION, query, found, scores, 4);
        collect(SNAKE, query, found, scores, 3);
        collect(CAMEL, query, found, scores, 3);
        collect(CODE_DASH, query, found, scores, 3);
        collect(ACRONYM_OR_CODE, query, found, scores, 2);

        List<String> values = new ArrayList<>(found.values());
        values.sort(Comparator
                .comparingInt((String s) -> scores.getOrDefault(s.toLowerCase(Locale.ROOT), 0)).reversed()
                .thenComparing(Comparator.comparingInt(String::length).reversed()));
        return normalize(values);
    }

    private void collect(Pattern pattern, String query, Map<String, String> found,
                         Map<String, Integer> scores, int score) {
        Matcher matcher = pattern.matcher(query);
        while (matcher.find()) {
            String value = (matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group(0)).trim();
            value = value.replaceAll("^[`\"'“”]+|[`\"'“”]+$", "");
            if (value.length() < 2 || value.length() > 80 || value.contains("\n")) {
                continue;
            }
            String key = value.toLowerCase(Locale.ROOT);
            found.putIfAbsent(key, value);
            scores.merge(key, score, Math::max);
        }
    }

    private List<String> normalize(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String value = item.trim().replaceAll("^[`\"'“”]+|[`\"'“”]+$", "");
            if (value.length() < 2 || value.length() > 80 || value.contains("\n")) {
                continue;
            }
            unique.putIfAbsent(value.toLowerCase(Locale.ROOT), value);
            if (unique.size() >= 3) {
                break;
            }
        }
        return new ArrayList<>(unique.values());
    }
}
