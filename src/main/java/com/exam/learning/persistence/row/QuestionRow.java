package com.exam.learning.persistence.row;

import lombok.Data;

/** 题库里的一道启用题（推荐候选的骨架，不含题面/答案）。 */
@Data
public class QuestionRow {

    private Long id;

    private Long bankId;

    private String category;

    private Integer type;

    private Integer difficulty;
}
