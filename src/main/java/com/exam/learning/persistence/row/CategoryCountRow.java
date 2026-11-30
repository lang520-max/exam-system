package com.exam.learning.persistence.row;

import lombok.Data;

/** 知识点可用题量（含 category 为空的「未分类」行）。 */
@Data
public class CategoryCountRow {

    /** 可能为 null：表示该题库里没有打知识点的题 */
    private String category;

    private Integer total;
}
