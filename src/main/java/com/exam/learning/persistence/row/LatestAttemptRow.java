package com.exam.learning.persistence.row;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 某道题的「最近一次真实作答」。
 *
 * <p>推荐需要两个信号：{@code lastAttemptAt}（判断 UNSEEN 与 48 小时冷却）和
 * 这次作答的结果/信心（判断 DUE_REVIEW）。用一条窗口函数查询一次拿到，
 * 而不是「先查 lastAttempt，再逐题查结果」——后者是典型的 N+1。</p>
 *
 * <p>{@code lastAttemptAt} 是 <b>lifetime</b> 的：30 天没练不等于「从未练过」，
 * 否则一个练过 500 道题的老用户会被系统当成新人，重新推荐一遍旧题。</p>
 */
@Data
public class LatestAttemptRow {

    private Long questionId;

    private Integer questionType;

    private String category;

    /** CORRECT / WRONG / PARTIAL / UNANSWERED / PENDING */
    private String verdict;

    private String confidence;

    private BigDecimal awardedScore;

    private BigDecimal fullScore;

    private LocalDateTime submittedAt;
}
