package com.exam.learning.domain;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.exam.learning.domain.PracticeScorePolicy.*;
import static org.assertj.core.api.Assertions.*;

class PracticeScorePolicyTest {
    private final PracticeScorePolicy policy = new PracticeScorePolicy();

    @ParameterizedTest
    @CsvSource({"CORRECT,3.00", "WRONG,-1.50", "UNANSWERED,0.00"})
    void simulationScores(Verdict verdict, String expected) {
        assertThat(policy.score(Mode.SIMULATION, new BigDecimal("0.5"), new BigDecimal("3"), verdict, null).value())
                .isEqualByComparingTo(expected);
    }

    @Test
    void roundsPerItemAndPreservesNegativeTotal() {
        var item = policy.score(Mode.SIMULATION, new BigDecimal("0.3333"), new BigDecimal("1"), Verdict.WRONG, null);
        assertThat(item.value()).isEqualByComparingTo("-0.33");
        var total = policy.total(List.of(item, item, item));
        assertThat(total.knownScore()).isEqualByComparingTo("-0.99");
        assertThat(total.finalized()).isTrue();
    }

    @Test
    void pendingIsNotZeroAndPartialIsPositive() {
        var pending = policy.score(Mode.SIMULATION, new BigDecimal("0.5"), BigDecimal.TEN, Verdict.PENDING, null);
        var partial = policy.score(Mode.SIMULATION, new BigDecimal("0.5"), BigDecimal.TEN, Verdict.PARTIAL, new BigDecimal("6.50"));
        var total = policy.total(List.of(pending, partial));
        assertThat(pending.value()).isNull();
        assertThat(total.knownScore()).isEqualByComparingTo("6.50");
        assertThat(total.pendingCount()).isEqualTo(1);
        assertThat(total.finalized()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"-0.1", "1.01", "0.12345"})
    void rejectsInvalidRatio(String ratio) {
        assertThatThrownBy(() -> policy.validatePenaltyRatio(new BigDecimal(ratio))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void freeModeRejectsPenaltyAndCannotAcceptForgedPartialPoints() {
        assertThatThrownBy(() -> policy.score(Mode.FREE, BigDecimal.ONE, BigDecimal.TEN, Verdict.WRONG, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.score(Mode.FREE, BigDecimal.ZERO, BigDecimal.TEN, Verdict.PARTIAL, new BigDecimal("11")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(policy.score(Mode.FREE, BigDecimal.ZERO, BigDecimal.TEN, Verdict.WRONG, null).value()).isZero();
    }
}
