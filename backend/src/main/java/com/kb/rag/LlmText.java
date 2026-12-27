package com.kb.rag;

import java.util.regex.Pattern;

public final class LlmText {

    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern FENCE = Pattern.compile("(?s)^```(?:json|text|markdown)?\\s*\\n?(.*?)\\n?```$");

    private LlmText() {
    }

    /**
     * Removes reasoning blocks some models emit and unwraps a single code fence.
     */
    public static String stripThinkAndFences(String raw) {
        if (raw == null) {
            return "";
        }
        String text = THINK.matcher(raw).replaceAll("").trim();
        var matcher = FENCE.matcher(text);
        if (matcher.matches()) {
            text = matcher.group(1).trim();
        }
        return text;
    }
}
