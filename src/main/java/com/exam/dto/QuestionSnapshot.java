package com.exam.dto;

import java.math.BigDecimal;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 试卷题目快照项 —— 记录「这份卷子考哪道题、该题在卷面上值多少分」。
 *
 * <p>题库里题目的分值后续可能被教师改动，但已经组好的试卷不应该跟着变，
 * 因此分值随题目一起快照进试卷。</p>
 */
@Data
@NoArgsConstructor
public class QuestionSnapshot {

    /** 题目 ID */
    private Long questionId;

    /** 该题在本卷中的分值 */
    private BigDecimal score;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private com.exam.entity.Question question;

    public QuestionSnapshot(Long questionId, BigDecimal score) {
        this.questionId = questionId;
        this.score = score;
    }
}