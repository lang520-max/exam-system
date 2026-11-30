package com.exam.learning.persistence.row;

import lombok.Data;

/** 主观题自评情况（按知识点分组）：只做展示与复习优先级，不混入客观题正确率。 */
@Data
public class SubjectiveStatRow {

    private String category;

    /** 已评价（含自评 0 分）的主观题数量 */
    private Integer evaluatedCount;

    /** 已提交但尚未评价的数量 */
    private Integer pendingCount;
}
