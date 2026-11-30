package com.exam.learning.application;

import com.exam.learning.domain.PracticeScorePolicy;

import java.math.BigDecimal;

/**
 * 规范化后的创建命令。
 *
 * <p>「规范化」是幂等的关键：同一份用户意图，{@code category=null} 与 {@code category=""}、
 * {@code count} 缺省与显式 10、{@code penaltyRatio} 缺省与显式 {@code "0.0000"}，
 * 都必须算出同一个 {@code payloadHash}。否则用户双击创建（第二次请求体可能少传了默认值）
 * 会得到 409，而不是同一个会话。</p>
 */
public record LearningCreateCommand(
        String requestId,
        String mode,
        String strategy,
        String sourceKind,
        Long bankId,
        Long examId,
        String category,
        Integer type,
        Integer difficulty,
        int count,
        BigDecimal penaltyRatio,
        Integer durationSeconds,
        String payloadHash,
        String filterJson,
        long seed) {

    public boolean paper() {
        return "PAPER".equals(sourceKind);
    }

    public boolean recommended() {
        return "RECOMMENDED".equals(strategy);
    }

    public PracticeScorePolicy.Mode policyMode() {
        return "FREE".equals(mode) ? PracticeScorePolicy.Mode.FREE : PracticeScorePolicy.Mode.SIMULATION;
    }
}
