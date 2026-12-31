package com.kb.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds concise citation excerpts centered around matched keywords or query terms
 * so users can immediately verify the relevant sentence in long child chunks.
 */
public final class ExcerptBuilder {

    private static final Pattern QUERY_TERM_PATTERN = Pattern.compile("[A-Za-z0-9_./:-]{2,}|[\\u4e00-\\u9fff]{2,}");
    private static final Pattern CHINESE_SPLIT_PATTERN = Pattern.compile(
            "什么时候|默认值|是什么|为什么|有什么|怎么|怎样|如何|什么|哪些|哪个|多少|是否|可以|默认|请问|一下|进行|[的是在从把被会与和或对中了呢吗]"
    );
    private static final Set<String> CHINESE_STOPWORDS = Set.of(
            "什么", "怎么", "怎样", "如何", "哪些", "哪个", "多少", "是否", "可以",
            "为什么", "有什么", "是什么", "默认", "默认值", "请问", "一下", "进行", "时候"
    );

    private ExcerptBuilder() {
    }

    public static String build(String content, List<String> keywords, String query, int maxChars) {
        if (content == null || maxChars <= 0) {
            return "";
        }
        String text = content.trim();
        if (text.length() <= maxChars) {
            return text;
        }
        if (maxChars == 1) {
            return "…";
        }

        int matchIndex = findBestMatchIndex(text, keywords, query);
        int prefixThreshold = Math.max(24, maxChars / 4);
        if (matchIndex < 0 || matchIndex <= prefixThreshold) {
            return prefixExcerpt(text, maxChars);
        }

        int bodyBudget = Math.max(1, maxChars - 2);
        int desiredStart = Math.max(0, matchIndex - bodyBudget / 4);
        int start = snapStartBoundary(text, desiredStart, matchIndex);
        int end = Math.min(text.length(), start + bodyBudget);

        if (end == text.length()) {
            // Pull start left to utilize full budget when match is near the tail.
            int pulled = Math.max(0, text.length() - (maxChars - 1));
            start = snapStartBoundary(text, pulled, matchIndex);
        } else {
            end = snapEndBoundary(text, start, end, matchIndex);
        }

        start = adjustLowSurrogate(text, start);
        end = adjustHighSurrogate(text, end);
        if (end <= start) {
            return prefixExcerpt(text, maxChars);
        }

        boolean hasPrefix = start > 0;
        boolean hasSuffix = end < text.length();
        String slice = text.substring(start, end).strip();
        int allowedSlice = maxChars - (hasPrefix ? 1 : 0) - (hasSuffix ? 1 : 0);
        if (slice.length() > allowedSlice) {
            int cut = adjustHighSurrogate(slice, Math.max(1, allowedSlice));
            slice = slice.substring(0, cut).stripTrailing();
        }
        return (hasPrefix ? "…" : "") + slice + (hasSuffix ? "…" : "");
    }

    private static int findBestMatchIndex(String text, List<String> keywords, String query) {
        String lowerText = text.toLowerCase(Locale.ROOT);

        List<String> sortedKeywords = new ArrayList<>();
        if (keywords != null) {
            for (String kw : keywords) {
                if (kw != null && kw.trim().length() >= 2) {
                    sortedKeywords.add(kw.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        sortedKeywords.sort(Comparator.comparingInt(String::length).reversed());
        for (String kw : sortedKeywords) {
            int idx = lowerText.indexOf(kw);
            if (idx >= 0) {
                return idx;
            }
        }

        if (query != null && !query.isBlank()) {
            Set<String> terms = new LinkedHashSet<>();
            Matcher matcher = QUERY_TERM_PATTERN.matcher(query);
            while (matcher.find()) {
                String term = matcher.group().trim();
                if (term.length() < 2 || CHINESE_STOPWORDS.contains(term)) {
                    continue;
                }
                if (isCjk(term.charAt(0))) {
                    terms.add(term);
                    for (String part : CHINESE_SPLIT_PATTERN.split(term)) {
                        String trimmed = part.trim();
                        if (trimmed.length() >= 2 && !CHINESE_STOPWORDS.contains(trimmed)) {
                            terms.add(trimmed);
                            if (trimmed.length() > 4) {
                                addCjkNgrams(terms, trimmed, 3);
                                addCjkNgrams(terms, trimmed, 2);
                            }
                        }
                    }
                } else {
                    terms.add(term.toLowerCase(Locale.ROOT));
                }
            }
            List<String> sortedTerms = new ArrayList<>(terms);
            sortedTerms.sort(Comparator.comparingInt(String::length).reversed());
            for (String term : sortedTerms) {
                int idx = lowerText.indexOf(term);
                if (idx >= 0) {
                    return idx;
                }
            }
        }

        return -1;
    }

    private static boolean isCjk(char ch) {
        return ch >= '\u4e00' && ch <= '\u9fff';
    }

    private static void addCjkNgrams(Set<String> target, String text, int n) {
        for (int i = 0; i + n <= text.length(); i++) {
            String gram = text.substring(i, i + n);
            if (!CHINESE_STOPWORDS.contains(gram)) {
                target.add(gram);
            }
        }
    }

    private static int snapStartBoundary(String text, int rawStart, int matchIndex) {
        if (rawStart <= 0) {
            return 0;
        }
        int searchLimit = Math.min(matchIndex, rawStart + 40);
        // Prefer starting right after a newline before the match.
        int newline = text.indexOf('\n', rawStart);
        if (newline >= 0 && newline < searchLimit) {
            int after = newline + 1;
            while (after < matchIndex && Character.isWhitespace(text.charAt(after))) {
                after++;
            }
            return after;
        }
        // Otherwise look for a sentence/clause boundary or whitespace shortly after rawStart.
        int softLimit = Math.min(matchIndex, rawStart + 24);
        for (int i = rawStart; i < softLimit; i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '；' || ch == '！' || ch == '？' || ch == ';' || ch == ' ') {
                int next = i + 1;
                while (next < matchIndex && Character.isWhitespace(text.charAt(next))) {
                    next++;
                }
                return next;
            }
        }
        return rawStart;
    }

    private static int snapEndBoundary(String text, int start, int rawEnd, int matchIndex) {
        int minEnd = Math.min(text.length(), Math.max(start + 1, matchIndex + 24));
        int searchStart = Math.max(minEnd, rawEnd - 24);
        for (int i = rawEnd; i >= searchStart; i--) {
            char ch = text.charAt(i - 1);
            if (ch == '\n' || ch == '。' || ch == '；' || ch == '！' || ch == '？') {
                return i;
            }
        }
        return rawEnd;
    }

    private static String prefixExcerpt(String text, int maxChars) {
        int end = adjustHighSurrogate(text, Math.max(1, maxChars - 1));
        return text.substring(0, end).stripTrailing() + "…";
    }

    private static int adjustLowSurrogate(String text, int index) {
        if (index > 0 && index < text.length() && Character.isLowSurrogate(text.charAt(index))) {
            return index + 1;
        }
        return index;
    }

    private static int adjustHighSurrogate(String text, int index) {
        if (index > 0 && index < text.length() && Character.isHighSurrogate(text.charAt(index - 1))) {
            return index - 1;
        }
        return index;
    }
}
