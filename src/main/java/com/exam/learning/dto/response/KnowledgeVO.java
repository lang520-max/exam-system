package com.exam.learning.dto.response;

import java.util.List;

/**
 * {@code GET /knowledge}：知识点自评 + 近期表现。
 *
 * <p>字段命名刻意区分「普通正确率」与「加权表现」：</p>
 * <ul>
 *   <li>{@code objective.accuracy}：正确题数 / 样本数，就是字面意思；</li>
 *   <li>{@code objective.evidenceRate}：把「蒙对」「没把握」按 0.25 / 0.5 折算后的表现指标。</li>
 * </ul>
 * 两者不能互相冒充 —— 界面上如果只显示一个数却叫「正确率」，用户会以为蒙对也算全对。
 */
public record KnowledgeVO(Long bankId, String ruleVersion, List<CategoryVO> categories) {

    /**
     * @param category          知识点名；null 表示「未分类」（可练、可记录，但不提供自评）
     * @param availableCount    该知识点当前可练题数
     * @param canSetPreference  是否允许自评（未分类为 false）
     * @param selfLevel         UNSET / UNFAMILIAR / REVIEW / FAMILIAR
     * @param preferenceVersion 无偏好时为 null
     */
    public record CategoryVO(
            String category,
            int availableCount,
            boolean canSetPreference,
            String selfLevel,
            Long preferenceVersion,
            ObjectiveVO objective,
            SubjectiveVO subjective) {
    }

    /** 客观题近期表现；无证据时两个 rate 为 null、level=INSUFFICIENT。 */
    public record ObjectiveVO(
            int sampleCount,
            int distinctDays,
            int correctCount,
            String accuracy,
            String evidenceRate,
            String level) {
    }

    /** 主观题自评情况：只做展示与复习优先级，不混入客观题正确率。 */
    public record SubjectiveVO(int evaluatedCount, int pendingCount) {
    }
}
