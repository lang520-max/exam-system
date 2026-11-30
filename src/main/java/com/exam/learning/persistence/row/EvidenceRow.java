package com.exam.learning.persistence.row;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一条客观题作答证据（供 {@code KnowledgeMasteryPolicy} 使用）。
 *
 * <p>只包含「本人真实提交」的字段：session 状态、题型、verdict 的过滤都在 SQL 里做，
 * 因为把未完成模拟、主观题自评、旧自由练习日志捞进来再在 Java 里筛，
 * 迟早会漏掉一个条件，让「来不及做」被算成「不会」。</p>
 */
@Data
public class EvidenceRow {

    /** 用作 policy 里的 attemptId（同一 item 只有一次提交，天然唯一） */
    private Long itemId;

    private Long questionId;

    /** 题目版本哈希：同题改内容才算新版本，改分值不算 */
    private String questionVersionHash;

    private String category;

    /** CORRECT / WRONG / UNANSWERED */
    private String verdict;

    /** NORMAL / UNSURE / GUESSED */
    private String confidence;

    private LocalDateTime submittedAt;
}
