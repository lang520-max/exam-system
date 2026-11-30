package com.exam.learning.dto.response;

import java.time.OffsetDateTime;

/**
 * 历史列表的一项。
 *
 * <p><b>不含快照、不含答案</b>：历史列表只是「我练过哪些轮」，点进去才走详情接口。
 * 把快照塞进列表，会让一次翻 20 页的请求把几百道题的题干和答案全捞出来。</p>
 */
public record SessionSummaryVO(
        Long id,
        String mode,
        String strategy,
        String status,
        Long bankId,
        int actualCount,
        String fullScore,
        String knownScore,
        Integer pendingCount,
        Boolean scoreFinalized,
        OffsetDateTime startedAt,
        OffsetDateTime deadlineAt,
        OffsetDateTime finishedAt) {
}
