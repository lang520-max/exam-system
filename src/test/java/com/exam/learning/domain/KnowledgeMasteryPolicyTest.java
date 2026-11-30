package com.exam.learning.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.exam.learning.domain.KnowledgeMasteryPolicy.*;
import static org.assertj.core.api.Assertions.*;

class KnowledgeMasteryPolicyTest {
    private final KnowledgeMasteryPolicy policy = new KnowledgeMasteryPolicy();
    private final Instant now = Instant.parse("2026-10-28T08:00:00Z");

    private Evidence e(long attempt, long question, Instant at, Outcome outcome, Confidence confidence) {
        return new Evidence(attempt, question, "version-1", at, outcome, confidence);
    }

    @Test
    void emptyAndSmallSamplesNeverClaimMastery() {
        assertThat(policy.summarize(List.of(), now).accuracy()).isNull();
        assertThat(policy.summarize(List.of(e(1, 1, now, Outcome.CORRECT, Confidence.NORMAL)), now).level())
                .isEqualTo(Level.INSUFFICIENT);
    }

    @Test
    void sameDayEvenTwentyCorrectIsStillInsufficient() {
        List<Evidence> inputs = new ArrayList<>();
        for (int i = 1; i <= 20; i++) inputs.add(e(i, i, now, Outcome.CORRECT, Confidence.NORMAL));
        assertThat(policy.summarize(inputs, now).level()).isEqualTo(Level.INSUFFICIENT);
    }

    @Test
    void repeatedCorrectWithinFortyEightHoursDoesNotEraseFailure() {
        var old = e(1, 1, now.minus(47, ChronoUnit.HOURS), Outcome.WRONG, Confidence.NORMAL);
        var repeat = e(2, 1, now, Outcome.CORRECT, Confidence.NORMAL);
        var result = policy.summarize(List.of(repeat, old, repeat), now);
        assertThat(result.sampleCount()).isEqualTo(1);
        assertThat(result.correctCount()).isZero();
    }

    @Test
    void independentRetryReplacesButDoesNotMultiplySample() {
        var old = e(1, 1, now.minus(48, ChronoUnit.HOURS), Outcome.WRONG, Confidence.NORMAL);
        var repeat = e(2, 1, now, Outcome.CORRECT, Confidence.NORMAL);
        var result = policy.summarize(List.of(old, repeat), now);
        assertThat(result.sampleCount()).isEqualTo(1);
        assertThat(result.correctCount()).isEqualTo(1);
    }

    @Test
    void guessedCorrectDoesNotBecomeStableDespitePerfectAccuracy() {
        List<Evidence> inputs = new ArrayList<>();
        for (int i = 1; i <= 6; i++) inputs.add(e(i, i, now.minus(i, ChronoUnit.DAYS), Outcome.CORRECT, Confidence.GUESSED));
        var result = policy.summarize(inputs, now);
        assertThat(result.accuracy()).isEqualByComparingTo("1");
        assertThat(result.evidenceRate()).isEqualByComparingTo("0.25");
        assertThat(result.level()).isEqualTo(Level.WEAK);
    }

    @Test
    void twoDatesAndFiveIndependentQuestionsCanBeStable() {
        List<Evidence> inputs = new ArrayList<>();
        for (int i = 1; i <= 5; i++) inputs.add(e(i, i, now.minus(i, ChronoUnit.DAYS), Outcome.CORRECT, Confidence.NORMAL));
        assertThat(policy.summarize(inputs, now).level()).isEqualTo(Level.STABLE);
    }

    @Test
    void retainsOnlyTwentyRecentUniqueQuestionsAndIgnoresFuture() {
        List<Evidence> inputs = new ArrayList<>();
        for (int i = 1; i <= 25; i++) inputs.add(e(i, i, now.minus(i, ChronoUnit.DAYS), Outcome.WRONG, Confidence.NORMAL));
        inputs.add(e(26, 26, now.minus(31, ChronoUnit.DAYS), Outcome.CORRECT, Confidence.NORMAL));
        inputs.add(e(27, 27, now.plusSeconds(1), Outcome.CORRECT, Confidence.NORMAL));
        var result = policy.summarize(inputs, now);
        assertThat(result.sampleCount()).isEqualTo(20);
        assertThat(result.correctCount()).isZero();
    }

    @Test
    void previousAttemptBeforeWindowStillPreventsImmediateRetryFromCounting() {
        var beforeWindow = e(1, 1, now.minus(30, ChronoUnit.DAYS).minusSeconds(1), Outcome.WRONG, Confidence.NORMAL);
        var immediatelyAfter = e(2, 1, now.minus(30, ChronoUnit.DAYS).plusSeconds(1), Outcome.CORRECT, Confidence.NORMAL);
        assertThat(policy.summarize(List.of(beforeWindow, immediatelyAfter), now).sampleCount()).isZero();
    }
}
