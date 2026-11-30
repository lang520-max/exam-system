package com.exam.learning.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 会话中的一道题 = 一次作答记录（V1 不另建 attempts 表）。
 *
 * <p>对应 V5 的 {@code learning_session_item}。几个容易混淆的列：</p>
 * <ul>
 *   <li>{@code draftAnswer}：暂存内容，模拟练习期间唯一的作答载体；</li>
 *   <li>{@code submittedAnswer}：提交/交卷时的最终答案，提交后不可再改；</li>
 *   <li>{@code awardedScore}：本题「得了多少」（非负），WRONG/UNANSWERED 为 0；</li>
 *   <li>{@code signedScore}：计入总分的值，可为负（模拟练习答错扣分）；</li>
 *   <li>{@code verdict=PENDING} 时两个分数都是 null —— 「未评价」不是 0 分。</li>
 * </ul>
 */
@Data
@TableName("learning_session_item")
public class LearningSessionItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;

    private Long userId;

    private Integer positionNo;

    private Long questionId;

    private Long bankId;

    private String category;

    private Integer questionType;

    private Integer difficulty;

    /** 完整题目快照（规范 JSON），历史判分只读它 */
    private String snapshotJson;

    private String snapshotHash;

    private String questionVersionHash;

    private BigDecimal fullScore;

    private String recommendationReason;

    private String draftAnswer;

    private String submittedAnswer;

    private String submissionRequestId;

    private String submissionPayloadHash;

    /** NORMAL / UNSURE / GUESSED */
    private String confidence;

    /** CORRECT / WRONG / PARTIAL / UNANSWERED / PENDING */
    private String verdict;

    /** AUTO / SELF；未评价为 null */
    private String gradingSource;

    private BigDecimal awardedScore;

    private BigDecimal signedScore;

    private LocalDateTime submittedAt;

    private LocalDateTime evaluatedAt;

    private LocalDateTime updatedAt;

    private Long version;

    public boolean submitted() {
        return submittedAt != null;
    }
}
