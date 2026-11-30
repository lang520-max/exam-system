package com.exam.learning.dto.response;

/**
 * 讲解任务的返回。
 *
 * <p>只给「能给学生看」的东西：状态、文本、失败短码、用量。
 * 不含内部提示词、密钥、供应商原始错误体。</p>
 *
 * @param cached 本次响应是否直接复用了已有结果（缓存命中或复用进行中的任务）；
 *               GET 查询恒为 false，它只是状态查询
 */
public record ExplanationVO(Long id, String status, boolean cached, String text,
                            String failureCode, UsageVO usage) {

    /** 供应商返回的真实用量；没有就整体为 null，不编造。 */
    public record UsageVO(Long promptTokens, Long completionTokens) {
    }
}
