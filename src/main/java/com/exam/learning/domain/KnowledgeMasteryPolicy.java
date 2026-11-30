package com.exam.learning.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 近期客观题表现，不能解释为考试通过概率。所有证据应由服务端查询并校验归属。 */
public final class KnowledgeMasteryPolicy {
    public static final String VERSION = "learning-mastery-v1";
    public static final Duration WINDOW = Duration.ofDays(30);
    public static final Duration INDEPENDENT_GAP = Duration.ofHours(48);
    private static final ZoneId STUDY_ZONE = ZoneId.of("Asia/Shanghai");

    public enum Confidence { NORMAL, UNSURE, GUESSED }
    public enum Outcome { CORRECT, WRONG, UNANSWERED }
    public enum Level { INSUFFICIENT, WEAK, DEVELOPING, STABLE }

    /** 只能构造自真实客观题提交；主观题自评及 AI 建议不进入此模型。 */
    public record Evidence(long attemptId, long questionId, String questionVersion,
                           Instant submittedAt, Outcome outcome, Confidence confidence) {
        public Evidence {
            if (attemptId <= 0 || questionId <= 0 || questionVersion == null || questionVersion.isBlank()) {
                throw new IllegalArgumentException("invalid evidence identity");
            }
            Objects.requireNonNull(submittedAt, "submittedAt");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(confidence, "confidence");
        }
    }

    public record Summary(int sampleCount, int distinctDays, int correctCount,
                          BigDecimal accuracy, BigDecimal evidenceRate, Level level) { }

    /** 题目版本标识：同一道题改了内容才算新版本（分值变化不算）。 */
    public record QuestionKey(long id, String version) { }

    /**
     * 挑出「独立表现」：每题每版本只保留最近一次<b>独立</b>作答。
     *
     * <p>独立 = 距同一题同一版本的上一次作答至少 {@link #INDEPENDENT_GAP}。
     * 连续重做（例如刚看完答案又做一遍）不替换独立表现，避免短期记住答案把分级抬高。</p>
     *
     * <p>抽成公开方法是为了让「复习信号」与「表现分级」用同一套判定：
     * 推荐里的「该复习了」必须看独立表现，否则一次短间隔的「记住答案做对」
     * 就会把之前的错题信号覆盖掉 —— 48 小时冷却只推迟出题，不会把信号还回来。</p>
     *
     * <p>传入的证据必须已按时间升序排列（服务层用 keyset 分页按 submitted_at, id 升序读取）；
     * 未在窗口内的记录只作为「上一次作答」参与间隔判断，本身不算独立表现。</p>
     */
    public static boolean isIndependent(Instant previousAt, Instant currentAt) {
        return previousAt == null || !currentAt.isBefore(previousAt.plus(INDEPENDENT_GAP));
    }

    public Map<QuestionKey, Evidence> selectIndependent(List<Evidence> evidence, Instant now) {
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(now, "now");
        Instant start = now.minus(WINDOW);
        List<Evidence> ordered = evidence.stream().filter(e -> !e.submittedAt().isAfter(now))
                .sorted(Comparator.comparing(Evidence::submittedAt).thenComparingLong(Evidence::attemptId)).toList();
        Map<QuestionKey, Evidence> previous = new HashMap<>();
        Map<QuestionKey, Evidence> independent = new HashMap<>();
        Map<Long, Evidence> seenIds = new HashMap<>();
        for (Evidence e : ordered) {
            Evidence duplicate = seenIds.putIfAbsent(e.attemptId(), e);
            if (duplicate != null) {
                if (!duplicate.equals(e)) {
                    throw new IllegalArgumentException("conflicting duplicate attemptId");
                }
                continue;
            }
            QuestionKey key = new QuestionKey(e.questionId(), e.questionVersion());
            Evidence last = previous.put(key, e);
            if (isIndependent(last == null ? null : last.submittedAt(), e.submittedAt())
                    && !e.submittedAt().isBefore(start)) {
                independent.put(key, e);
            }
        }
        return independent;
    }

    /**
     * 用已选好的独立表现计算汇总：最近 20 道不同题，权重与阈值不变。
     *
     * <p>与 {@link #summarize(List, Instant)} 的唯一区别是「独立表现由调用方提供」——
     * 服务层可能已经分页读取并按题去重，不必把整份证据再传进来。</p>
     */
    public Summary summarizeIndependent(Collection<Evidence> independent) {
        Objects.requireNonNull(independent, "independent");
        List<Evidence> samples = new ArrayList<>(independent);
        samples.sort(Comparator.comparing(Evidence::submittedAt).thenComparingLong(Evidence::attemptId).reversed());
        samples = samples.subList(0, Math.min(20, samples.size()));
        int count = samples.size();
        int correct = 0;
        BigDecimal weight = BigDecimal.ZERO;
        for (Evidence e : samples) {
            if (e.outcome() == Outcome.CORRECT) {
                correct++;
                weight = weight.add(switch (e.confidence()) {
                    case NORMAL -> BigDecimal.ONE;
                    case UNSURE -> new BigDecimal("0.50");
                    case GUESSED -> new BigDecimal("0.25");
                });
            }
        }
        int days = (int) samples.stream().map(e -> e.submittedAt().atZone(STUDY_ZONE).toLocalDate()).distinct().count();
        if (count == 0) {
            return new Summary(0, 0, 0, null, null, Level.INSUFFICIENT);
        }
        BigDecimal denominator = BigDecimal.valueOf(count);
        BigDecimal accuracy = BigDecimal.valueOf(correct).divide(denominator, 4, RoundingMode.HALF_UP);
        BigDecimal rate = weight.divide(denominator, 4, RoundingMode.HALF_UP);
        // 用未舍入的权重比较边界，避免 0.84999 显示舍入后误升为 STABLE。
        Level level = count < 5 || days < 2 ? Level.INSUFFICIENT
                : weight.compareTo(denominator.multiply(new BigDecimal("0.60"))) < 0 ? Level.WEAK
                : weight.compareTo(denominator.multiply(new BigDecimal("0.85"))) < 0 ? Level.DEVELOPING
                : Level.STABLE;
        return new Summary(count, days, correct, accuracy, rate, level);
    }

    /** 一次性版本：先挑独立表现，再汇总。 */
    public Summary summarize(List<Evidence> evidence, Instant now) {
        return summarizeIndependent(selectIndependent(evidence, now).values());
    }
}
