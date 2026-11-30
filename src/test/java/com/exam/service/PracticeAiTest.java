package com.exam.service;

import java.math.BigDecimal;
import com.exam.common.constant.Correctness;
import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.exam.mapper.QuestionBankMapper;
import com.exam.mapper.QuestionMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PracticeAiTest {
    @Test
    void subjectiveFeedbackIsSeparateAndFailureRemainsUnjudged() {
        QuestionMapper mapper = mock(QuestionMapper.class);
        AiGradingService ai = mock(AiGradingService.class);
        PracticeService service = new PracticeService(mapper, mock(QuestionBankMapper.class), ai);
        Question q = new Question();
        q.setStatus(1);
        q.setId(1L); q.setType(QuestionType.ESSAY); q.setContent("题目"); q.setAnswer("答案"); q.setScore(BigDecimal.TEN);
        when(mapper.selectById(1L)).thenReturn(q);
        when(ai.isEnabled()).thenReturn(true);
        when(ai.grade(anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(new AiGradingService.AiScore(6, Correctness.PARTIAL, "部分正确", "test"))
                .thenReturn(null);
        assertThat(service.check(1L, "作答").getAiScore()).isNull();
        var feedback = service.check(1L, "作答", true);
        assertThat(feedback.getJudged()).isFalse();
        assertThat(feedback.getCorrect()).isNull();
        assertThat(feedback.getAiScore()).isEqualTo(6);
        assertThat(feedback.getAiReason()).isEqualTo("部分正确");
        assertThat(service.check(1L, "作答", true).getAiScore()).isNull();
        service.check(1L, " ", true);
        verify(ai, times(2)).grade(anyString(), anyString(), anyInt(), anyString());
    }
}
