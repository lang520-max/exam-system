package com.exam.learning.dto.response;

import java.util.List;

/** 历史分页。{@code size} 上限 50，避免一次拉全量。 */
public record SessionPageVO(List<SessionSummaryVO> records, long total, int page, int size) {
}
