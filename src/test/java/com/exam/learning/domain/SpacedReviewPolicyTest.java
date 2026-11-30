package com.exam.learning.domain;

import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.assertThat;

class SpacedReviewPolicyTest {
    private final SpacedReviewPolicy policy=new SpacedReviewPolicy();
    private final LocalDateTime start=LocalDateTime.of(2026,10,1,9,0);
    @Test void independentSecureReviewsGrowToThirtyDays() {
        var state=policy.apply(null,start,"CORRECT","NORMAL");
        for (int days : new int[]{2,4,7,14,30,30}) {
            assertThat(state.dueAt()).isEqualTo(state.anchorAt().plusDays(days));
            state=policy.apply(state,state.dueAt(),"CORRECT","NORMAL");
        }
    }
    @Test void wrongAndUncertainResetToTwoDays() {
        var state=policy.apply(null,start,"CORRECT","NORMAL");
        state=policy.apply(state,state.dueAt(),"CORRECT","NORMAL");
        for (String signal : new String[]{"WRONG","PARTIAL","UNANSWERED","GUESSED","UNSURE"}) {
            var reset=policy.apply(state,start.plusDays(10),signal.equals("GUESSED") || signal.equals("UNSURE") ? "CORRECT" : signal,signal);
            assertThat(reset.stage()).isZero();
            assertThat(reset.dueAt()).isEqualTo(start.plusDays(12));
        }
    }
    @Test void immediateCorrectionDoesNotEraseFailure() {
        var state=policy.apply(null,start,"WRONG","NORMAL");
        state=policy.apply(state,start.plusMinutes(2),"CORRECT","NORMAL");
        assertThat(state.stage()).isZero(); assertThat(state.signal()).isEqualTo("WRONG");
        assertThat(state.dueAt()).isEqualTo(start.plusDays(2).plusMinutes(2));
        state=policy.apply(state,state.dueAt(),"CORRECT","NORMAL");
        assertThat(state.stage()).isZero(); assertThat(state.signal()).isEqualTo("CORRECT");
    }
    @Test void earlyIndependentPracticeDoesNotAdvanceFourDayInterval() {
        var state=policy.apply(null,start,"CORRECT","NORMAL");
        state=policy.apply(state,start.plusDays(2),"CORRECT","NORMAL");
        state=policy.apply(state,start.plusDays(4),"CORRECT","NORMAL");
        assertThat(state.stage()).isEqualTo(1);
        assertThat(state.dueAt()).isEqualTo(start.plusDays(6));
    }
    @Test void pendingSelfAssessmentHasNoDueDate() {
        var state=policy.apply(null,start,"PENDING","NORMAL");
        assertThat(state.pending()).isTrue(); assertThat(state.dueAt()).isNull();
    }
    @Test void confidenceCorrectionReplaysDeterministically() {
        var secure=policy.apply(null,start,"CORRECT","NORMAL");
        secure=policy.apply(secure,start.plusDays(2),"CORRECT","NORMAL");
        var guessed=policy.apply(null,start,"CORRECT","GUESSED");
        guessed=policy.apply(guessed,start.plusDays(2),"CORRECT","NORMAL");
        assertThat(secure.stage()).isEqualTo(1); assertThat(guessed.stage()).isZero();
    }
}
