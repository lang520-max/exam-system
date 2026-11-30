package com.exam.learning.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Objects;

/** 学习训练计分规则；不得用于替换正式考试的判分引擎。 */
public final class PracticeScorePolicy {
    public static final String VERSION = "learning-score-v1";
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    public enum Mode { FREE, SIMULATION }
    public enum Verdict { CORRECT, WRONG, PARTIAL, UNANSWERED, PENDING }

    /** PENDING 的值为 null；数值 0 仅代表已完成的零分结论。 */
    public record ItemScore(BigDecimal value, boolean finalized) {
        public ItemScore {
            if (finalized != (value != null)) {
                throw new IllegalArgumentException("finalized must match presence of score");
            }
        }
    }

    public record Total(BigDecimal knownScore, int pendingCount, boolean finalized) { }

    public BigDecimal validatePenaltyRatio(BigDecimal ratio) {
        Objects.requireNonNull(ratio, "penaltyRatio");
        if (ratio.compareTo(BigDecimal.ZERO) < 0 || ratio.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException("penaltyRatio must be between 0 and 1");
        }
        return ratio.setScale(4, RoundingMode.UNNECESSARY);
    }

    /**
     * fullScore 来自服务端会话快照；比例为小数（0.5 表示 50%）。
     * awardedScore 仅用于已复核的主观题部分分，由服务层校验评分人和权限。
     */
    public ItemScore score(Mode mode, BigDecimal penaltyRatio, BigDecimal fullScore,
                           Verdict verdict, BigDecimal awardedScore) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(verdict, "verdict");
        BigDecimal ratio = validatePenaltyRatio(penaltyRatio);
        BigDecimal full = Objects.requireNonNull(fullScore, "fullScore")
                .setScale(2, RoundingMode.UNNECESSARY);
        if (full.signum() <= 0) {
            throw new IllegalArgumentException("fullScore must be positive");
        }
        if (mode == Mode.FREE && ratio.signum() != 0) {
            throw new IllegalArgumentException("FREE mode has no wrong-answer penalty");
        }
        if (verdict != Verdict.PARTIAL && awardedScore != null) {
            throw new IllegalArgumentException("awardedScore only applies to PARTIAL");
        }
        return switch (verdict) {
            case PENDING -> new ItemScore(null, false);
            case UNANSWERED -> new ItemScore(ZERO, true);
            case CORRECT -> new ItemScore(full, true);
            case WRONG -> new ItemScore(full.multiply(ratio).negate()
                    .setScale(2, RoundingMode.HALF_UP), true);
            case PARTIAL -> {
                BigDecimal partial = Objects.requireNonNull(awardedScore, "awardedScore")
                        .setScale(2, RoundingMode.UNNECESSARY);
                if (partial.signum() <= 0 || partial.compareTo(full) >= 0) {
                    throw new IllegalArgumentException("PARTIAL score must be greater than 0 and less than fullScore");
                }
                yield new ItemScore(partial, true);
            }
        };
    }

    /** 每题先舍入到两位小数，再累加；不把负总分夹到零。 */
    public Total total(Collection<ItemScore> items) {
        Objects.requireNonNull(items, "items");
        BigDecimal sum = ZERO;
        int pending = 0;
        for (ItemScore item : items) {
            Objects.requireNonNull(item, "item");
            if (!item.finalized()) {
                pending++;
            } else {
                sum = sum.add(item.value());
            }
        }
        return new Total(sum.setScale(2, RoundingMode.UNNECESSARY), pending, pending == 0);
    }
}
