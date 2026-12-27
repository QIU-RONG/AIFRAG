package com.kb.document;

import org.springframework.stereotype.Component;

/**
 * Lightweight token estimator used when no model-specific tokenizer is wired in.
 * CJK characters count as one token each; non-CJK text is approximated as one
 * token per four characters. All budgets in the system are expressed in these
 * token units and can be swapped for a real tokenizer later.
 */
@Component
public class TokenEstimator {

    public int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        int nonCjk = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                if (nonCjk > 0) {
                    tokens += Math.ceil(nonCjk / 4.0);
                    nonCjk = 0;
                }
            } else if (isCjk(cp)) {
                if (nonCjk > 0) {
                    tokens += Math.ceil(nonCjk / 4.0);
                    nonCjk = 0;
                }
                tokens += 1;
            } else {
                nonCjk++;
            }
        }
        if (nonCjk > 0) {
            tokens += Math.ceil(nonCjk / 4.0);
        }
        return (int) Math.ceil(tokens);
    }

    private static boolean isCjk(int cp) {
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }

    /**
     * Truncates to the largest prefix whose estimated token count is <= maxTokens.
     */
    public String truncateToTokens(String text, int maxTokens) {
        if (text == null) {
            return "";
        }
        if (maxTokens <= 0) {
            return "";
        }
        if (estimate(text) <= maxTokens) {
            return text;
        }
        int low = 0;
        int high = text.length();
        int best = 0;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            int charEnd = mid;
            if (charEnd > 0 && charEnd < text.length() && Character.isHighSurrogate(text.charAt(charEnd - 1))) {
                charEnd++;
            }
            if (charEnd > high) {
                // This boundary falls inside a surrogate pair at the top of the range.
                high = mid - 1;
                continue;
            }
            if (estimate(text.substring(0, charEnd)) <= maxTokens) {
                best = charEnd;
                low = charEnd + 1;
            } else {
                high = mid - 1;
            }
        }
        return text.substring(0, best);
    }
}
