package com.exam.common.constant;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 组卷和导入共用的分值规则。 */
public final class ExamScores {
    private static final BigDecimal DEFAULT_PASS_RATE = new BigDecimal("0.60");
    private static final BigDecimal MAX_INPUT_EXCLUSIVE = new BigDecimal("10000000000");

    private ExamScores() {
    }

    public static boolean isValidInput(BigDecimal score) {
        return score != null && score.stripTrailingZeros().scale() <= 2
                && score.abs().compareTo(MAX_INPUT_EXCLUSIVE) < 0;
    }

    public static BigDecimal defaultPassScore(BigDecimal totalScore) {
        return totalScore.multiply(DEFAULT_PASS_RATE).setScale(0, RoundingMode.CEILING).min(totalScore);
    }
}
