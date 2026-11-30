package com.exam.learning.dto.response;

import java.util.List;
import java.time.OffsetDateTime;

/** No answers, source snapshots or model inputs are exposed. */
public record DailyPlanVO(String date, String ruleVersion, int requestedCount, int actualCount,
                          int remainingCount, boolean goalReached, boolean shortage, int dueCount, int weakCount, int unseenCount,
                          int availableDue, int scheduledCount, int todayAnswered, int todayPending,
                          OffsetDateTime nextReviewAt, List<ReviewVO> reviews, List<TaskVO> activeTasks) {
    public record ReviewVO(long questionId, String category, OffsetDateTime dueAt, String signal, boolean due) { }
    public record TaskVO(long id, int actualCount, long submittedCount) { }
}
