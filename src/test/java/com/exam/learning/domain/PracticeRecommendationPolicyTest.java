package com.exam.learning.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.exam.learning.domain.PracticeRecommendationPolicy.*;
import static org.assertj.core.api.Assertions.*;

class PracticeRecommendationPolicyTest {
    private final PracticeRecommendationPolicy policy = new PracticeRecommendationPolicy();
    private final Instant now = Instant.parse("2026-10-28T08:00:00Z");
    private final Scope scope = new Scope(1, "积分", 0, 2);
    private Candidate c(long id, SelfLevel self, boolean review, Instant last) {
        return new Candidate(id, 1, "积分", 0, 2, true, self, false, review, last);
    }

    @Test
    void fillsQuotaDeterministicallyWithoutDuplicateQuestions() {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 1; i <= 10; i++) candidates.add(c(i, SelfLevel.UNSET, true, now.minus(3, ChronoUnit.DAYS)));
        for (int i = 11; i <= 20; i++) candidates.add(c(i, SelfLevel.UNFAMILIAR, false, null));
        for (int i = 21; i <= 30; i++) candidates.add(c(i, SelfLevel.UNSET, false, null));
        var result = policy.plan(scope, candidates, 10, 123, now);
        assertThat(result.questions().stream().filter(q -> q.reason() == Bucket.DUE_REVIEW).count()).isEqualTo(5);
        assertThat(result.questions().stream().filter(q -> q.reason() == Bucket.WEAK).count()).isEqualTo(3);
        assertThat(result.questions().stream().filter(q -> q.reason() == Bucket.UNSEEN).count()).isEqualTo(2);
        assertThat(result.questions().stream().map(Selected::questionId).distinct().count()).isEqualTo(10);
        Collections.reverse(candidates);
        assertThat(policy.plan(scope, candidates, 10, 123, now)).isEqualTo(result);
    }

    @Test
    void neverLeavesScopeOrIncludesDisabledAndJustPracticedQuestions() {
        var candidates = List.of(c(1, SelfLevel.UNSET, false, null), c(2, SelfLevel.UNSET, false, now),
                new Candidate(3, 2, "积分", 0, 2, true, SelfLevel.UNSET, false, false, null),
                new Candidate(4, 1, "导数", 0, 2, true, SelfLevel.UNSET, false, false, null),
                new Candidate(5, 1, "积分", 0, 2, false, SelfLevel.UNSET, false, false, null),
                new Candidate(6, 1, "积分", 1, 2, true, SelfLevel.UNSET, false, false, null));
        var result = policy.plan(scope, candidates, 10, 1, now);
        assertThat(result.questions()).extracting(Selected::questionId).containsExactly(1L);
        assertThat(result.shortage()).isTrue();
    }

    @Test
    void emptyPoolIsReportedAndFallbackFillsWithinSameScope() {
        assertThat(policy.plan(scope, List.of(), 3, 1, now).questions()).isEmpty();
        var candidates = List.of(c(1, SelfLevel.FAMILIAR, false, now.minus(3, ChronoUnit.DAYS)),
                c(2, SelfLevel.FAMILIAR, false, now.minus(4, ChronoUnit.DAYS)));
        assertThat(policy.plan(scope, candidates, 2, 1, now).shortage()).isFalse();
    }
}
