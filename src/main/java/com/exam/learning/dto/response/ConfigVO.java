package com.exam.learning.dto.response;

import com.exam.learning.domain.KnowledgeMasteryPolicy;
import com.exam.learning.domain.PracticeRecommendationPolicy;
import com.exam.learning.domain.PracticeScorePolicy;

/**
 * {@code GET /config}：前端据此决定是否展示学习入口、是否显示 AI 按钮。
 *
 * <p>规则版本一起返回，是为了让「页面显示的说明文字」和「后端实际用的规则」能对得上：
 * 将来规则升到 v2，页面可以据此提示「近期表现口径已更新」，而不是无声地换算法。</p>
 */
public record ConfigVO(
        boolean enabled,
        boolean aiEnabled,
        String defaultPenaltyRatio,
        int maxRandomCount,
        int maxPaperCount,
        String scoreRuleVersion,
        String masteryRuleVersion,
        String recommendationRuleVersion) {

    public static ConfigVO of(String defaultPenaltyRatio, int maxRandomCount, int maxPaperCount,
                              boolean aiEnabled) {
        return new ConfigVO(true, aiEnabled, defaultPenaltyRatio, maxRandomCount, maxPaperCount,
                PracticeScorePolicy.VERSION,
                KnowledgeMasteryPolicy.VERSION,
                PracticeRecommendationPolicy.VERSION);
    }
}
