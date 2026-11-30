package com.exam.learning.persistence.row;

import lombok.Data;

/** 有启用题目的题库（{@code GET /banks} 的数据源）。 */
@Data
public class BankRow {

    private Long id;

    private String name;

    private String subject;

    private Integer total;
}
