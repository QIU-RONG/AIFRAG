package com.kb.document;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenEstimatorTest {

    private final TokenEstimator estimator = new TokenEstimator();

    @Test
    void estimatesCjkAndLatinText() {
        assertThat(estimator.estimate("")).isZero();
        assertThat(estimator.estimate("你好世界")).isEqualTo(4);
        assertThat(estimator.estimate("abcdefgh")).isEqualTo(2);
        assertThat(estimator.estimate("你好ab")).isEqualTo(3);
        assertThat(estimator.estimate("   \n\t ")).isZero();
    }

    @Test
    void truncationNeverExceedsBudget() {
        TokenEstimator estimator = new TokenEstimator();
        String text = "汉字内容".repeat(80) + "word ".repeat(40);
        String limited = estimator.truncateToTokens(text, 30);
        assertThat(estimator.estimate(limited)).isLessThanOrEqualTo(30);
        assertThat(limited.length()).isLessThan(text.length());
        assertThat(estimator.truncateToTokens("abc", 0)).isEmpty();
        assertThat(estimator.truncateToTokens("abc", 100)).isEqualTo("abc");
    }

    @Test
    void truncationKeepsSurrogatePairsIntact() {
        TokenEstimator estimator = new TokenEstimator();
        String emoji = "😀";
        String text = emoji.repeat(20);
        for (int budget = 1; budget <= 20; budget++) {
            String limited = estimator.truncateToTokens(text, budget);
            assertThat(limited.length() % 2).isZero();
            assertThat(estimator.estimate(limited)).isLessThanOrEqualTo(budget);
        }
    }
}
