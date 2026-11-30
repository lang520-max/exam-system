package com.exam.learning.dto.response;

import java.math.BigDecimal;

/**
 * {@code GET /papers} 的一项：本人可用的完整卷元信息。
 *
 * <p>只给元信息（题数、卷面分、时长），不给题目构成 —— 学生不该在开始前
 * 就拿到「这份卷子考哪几道题」。{@code duration} 单位是<b>分钟</b>，与
 * {@code exam.duration} 一致；创建会话时若需要秒，前端乘 60 或直接省略让服务端取默认值。</p>
 */
public record PaperVO(Long id, String title, int questionCount, BigDecimal totalScore, Integer duration) {
}
