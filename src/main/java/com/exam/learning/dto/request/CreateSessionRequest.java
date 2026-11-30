package com.exam.learning.dto.request;

import lombok.Data;

/**
 * 创建学习会话。
 *
 * <p>刻意<b>没有</b> userId 字段：所有归属来自 JWT，请求体里带 userId 只会让人误以为可以指定别人。
 * 分值、正确答案、判分结果同样不在请求里 —— 它们只能来自服务端快照。</p>
 *
 * <p>{@code penaltyRatio} 用字符串接收（如 {@code "0.5000"}），因为接口契约规定
 * 「最多四位小数的字符串」；用 double 接会在 0.1+0.2 这类值上出现精度噪声，
 * 而这是计分口径，不能有噪声。</p>
 */
@Data
public class CreateSessionRequest {

    /** 创建幂等键（前端生成 UUID） */
    private String requestId;

    /** FREE / SIMULATION */
    private String mode;

    /** RANDOM / RECOMMENDED / PAPER */
    private String strategy;

    private Source source;

    /** 请求题量（BANK 1～50；PAPER 由服务器决定） */
    private Integer count;

    /** 答错扣分比例，0～1 的最多四位小数 */
    private String penaltyRatio;

    /** 模拟练习时长（秒，300～10800） */
    private Integer durationSeconds;

    /** 选题范围 */
    @Data
    public static class Source {

        /** BANK / PAPER */
        private String kind;

        private Long bankId;

        /** 完整卷 ID（kind=PAPER 时必填） */
        private Long examId;

        /** 知识点，null 表示不限 */
        private String category;

        /** 题型 0～4，null 表示不限 */
        private Integer type;

        /** 难度 1～3，null 表示不限 */
        private Integer difficulty;
    }
}
