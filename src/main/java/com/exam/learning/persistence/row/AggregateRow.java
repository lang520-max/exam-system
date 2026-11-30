package com.exam.learning.persistence.row;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 会话得分聚合结果。
 *
 * <p>由数据库 {@code SUM(signed_score)} + {@code COUNT(verdict='PENDING')} 算出，
 * 而不是在 Java 里「上一次总分 + 本次得分」：自评可以重复提交，
 * 增量相加会在重试时把同一题的分加两遍。</p>
 */
@Data
public class AggregateRow {

    private BigDecimal knownScore;

    private Integer pendingCount;
}
