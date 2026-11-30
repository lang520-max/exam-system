package com.exam.learning.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/** 固定规则推荐，无模型调用；范围由用户选择，题量不足时如实返回。 */
public final class PracticeRecommendationPolicy {
    public static final String VERSION = "learning-recommend-v1";
    private static final Duration COOLDOWN = Duration.ofHours(48);

    public enum SelfLevel { UNSET, UNFAMILIAR, REVIEW, FAMILIAR }
    public enum Bucket { DUE_REVIEW, WEAK, UNSEEN, OTHER }
    public record Scope(long bankId, String category, Integer type, Integer difficulty) {
        public Scope {
            if (bankId <= 0 || (category != null && category.isBlank())
                    || (type != null && (type < 0 || type > 4))
                    || (difficulty != null && (difficulty < 1 || difficulty > 3))) {
                throw new IllegalArgumentException("invalid recommendation scope");
            }
        }
    }
    public record Candidate(long questionId, long bankId, String category, int type, int difficulty,
                            boolean enabled, SelfLevel selfLevel, boolean measuredWeak,
                            boolean needsReview, Instant lastAttemptAt) {
        public Candidate {
            if (questionId <= 0 || bankId <= 0 || type < 0 || type > 4 || difficulty < 1 || difficulty > 3) {
                throw new IllegalArgumentException("invalid candidate");
            }
            Objects.requireNonNull(selfLevel, "selfLevel");
        }
    }
    public record Selected(long questionId, Bucket reason) { }
    public record Plan(List<Selected> questions, int requestedCount, int eligibleCount, boolean shortage) {
        public Plan { questions = List.copyOf(questions); }
    }

    /**
     * 目标配额：50% 到期复习、30% 薄弱点、余量未练题；缺额按上述顺序及 OTHER 补足。
     * 候选必须来自同一用户的信号聚合，参数不接受浏览器传入的“掌握程度”。
     */
    public Plan plan(Scope scope, List<Candidate> candidates, int count, long seed, Instant now) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(now, "now");
        if (count < 1 || count > 50) {
            throw new IllegalArgumentException("count must be between 1 and 50");
        }
        Set<Long> seen = new HashSet<>();
        List<Candidate> eligible = new ArrayList<>();
        // 排序后再洗牌，保证相同种子不受 SQL 返回顺序影响。
        for (Candidate c : candidates.stream().sorted(Comparator.comparingLong(Candidate::questionId)).toList()) {
            if (!seen.add(c.questionId())) {
                throw new IllegalArgumentException("duplicate candidate questionId");
            }
            if (!c.enabled() || c.bankId() != scope.bankId()
                    || (scope.category() != null && !scope.category().equals(c.category()))
                    || (scope.type() != null && scope.type() != c.type())
                    || (scope.difficulty() != null && scope.difficulty() != c.difficulty())
                    || (c.lastAttemptAt() != null && c.lastAttemptAt().isAfter(now.minus(COOLDOWN)))) {
                continue;
            }
            eligible.add(c);
        }
        Collections.shuffle(eligible, new Random(seed));
        List<Selected> selected = new ArrayList<>();
        Set<Long> selectedIds = new HashSet<>();
        int reviewQuota = (count + 1) / 2;
        int weakQuota = (count * 3) / 10;
        take(eligible, selected, selectedIds, Bucket.DUE_REVIEW, reviewQuota);
        take(eligible, selected, selectedIds, Bucket.WEAK, weakQuota);
        take(eligible, selected, selectedIds, Bucket.UNSEEN, count - reviewQuota - weakQuota);
        for (Bucket bucket : Bucket.values()) {
            take(eligible, selected, selectedIds, bucket, count - selected.size());
        }
        return new Plan(selected, count, eligible.size(), selected.size() < count);
    }

    private Bucket bucket(Candidate c) {
        if (c.needsReview()) return Bucket.DUE_REVIEW;
        if (c.measuredWeak() || c.selfLevel() == SelfLevel.UNFAMILIAR || c.selfLevel() == SelfLevel.REVIEW) {
            return Bucket.WEAK;
        }
        return c.lastAttemptAt() == null ? Bucket.UNSEEN : Bucket.OTHER;
    }

    private void take(List<Candidate> candidates, List<Selected> selected, Set<Long> ids, Bucket bucket, int count) {
        if (count <= 0) return;
        for (Candidate c : candidates) {
            if (bucket(c) == bucket && ids.add(c.questionId())) {
                selected.add(new Selected(c.questionId(), bucket));
                if (--count == 0) return;
            }
        }
    }
}
