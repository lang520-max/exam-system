package com.exam.learning.dto.response;

/** {@code GET /banks} 的一项：当前有启用题目的题库。 */
public record BankVO(Long id, String name, String subject, int total) {
}
