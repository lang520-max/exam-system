package com.exam.learning.dto.response;

import java.time.OffsetDateTime;

/** 暂存结果：只回版本与时间，不回题目内容。 */
public record DraftVO(Long itemId, Long version, OffsetDateTime savedAt) {
}
