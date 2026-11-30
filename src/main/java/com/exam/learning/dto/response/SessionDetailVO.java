package com.exam.learning.dto.response;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 会话详情（创建、查看、结束、放弃都返回它）。
 *
 * <p>「哪些字段能给」由服务层按模式与状态决定，而不是由前端隐藏：</p>
 * <ul>
 *   <li>模拟练习进行中：{@code knownScore / pendingCount / scoreFinalized} 为 null，
 *       每题的 verdict / 分数 / 参考答案 / 解析都不出现 —— 中途给正误就等于给了答案分布；</li>
 *   <li>自由练题：只有<b>已提交</b>的那道题给反馈，其余题继续隐藏；</li>
 *   <li>放弃的会话：未提交题仍然隐藏参考答案。</li>
 * </ul>
 */
public record SessionDetailVO(
        Long id,
        String mode,
        String strategy,
        String status,
        Long bankId,
        String penaltyRatio,
        int requestedCount,
        int actualCount,
        boolean shortage,
        String fullScore,
        String knownScore,
        Integer pendingCount,
        Boolean scoreFinalized,
        OffsetDateTime serverNow,
        OffsetDateTime startedAt,
        OffsetDateTime deadlineAt,
        Long version,
        List<ItemVO> items) {

    /** 选项固定是数组或 null，不再把 JSON 字符串套一层。 */
    public record OptionVO(String label, String content) {
    }

    /**
     * 一道题。
     *
     * <p>前 15 个字段是「题目 + 作答状态」，永远返回；
     * 后 7 个是「判分反馈」，只在允许时给值（否则为 null）。</p>
     */
    public record ItemVO(
            Long id,
            int position,
            Long questionId,
            int type,
            int difficulty,
            String category,
            String content,
            List<OptionVO> options,
            String fullScore,
            String recommendationReason,
            String draftAnswer,
            String submittedAnswer,
            String confidence,
            boolean submitted,
            Long version,
            String verdict,
            String gradingSource,
            String awardedScore,
            String signedScore,
            String correctAnswer,
            String analysis,
            OffsetDateTime evaluatedAt) {
    }
}
