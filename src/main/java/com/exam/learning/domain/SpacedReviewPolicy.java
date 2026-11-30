package com.exam.learning.domain;

import java.time.LocalDateTime;

/** Deterministic schedule rebuilt from saved attempts; never calls a model. */
public final class SpacedReviewPolicy {
    public static final String VERSION = "spaced-review-v1";
    private static final int[] DAYS = {2, 4, 7, 14, 30};

    public record State(LocalDateTime lastAttemptAt, LocalDateTime anchorAt,
                        int stage, String signal, boolean pending) {
        public LocalDateTime dueAt() {
            if (anchorAt == null) return null;
            LocalDateTime scheduled = anchorAt.plusDays(DAYS[stage]);
            LocalDateTime cooldown = lastAttemptAt.plusHours(48);
            return scheduled.isAfter(cooldown) ? scheduled : cooldown;
        }
    }

    /** Corrections within 48h cannot extend the learned interval; adverse signals reset it. */
    public State apply(State previous, LocalDateTime at, String verdict, String confidence) {
        if ("PENDING".equals(verdict) || verdict == null) {
            return new State(at, previous == null ? null : previous.anchorAt(),
                    previous == null ? 0 : previous.stage(), "PENDING", true);
        }
        boolean independent = previous == null || !at.isBefore(previous.lastAttemptAt().plusHours(48));
        boolean secure = "CORRECT".equals(verdict) && "NORMAL".equals(confidence);
        if (!secure) return new State(at, at, 0, verdict.equals("CORRECT") ? confidence : verdict, false);
        if (previous == null || previous.anchorAt() == null) return new State(at, at, 0, "CORRECT", false);
        if (!independent || at.isBefore(previous.dueAt())) return new State(at, previous.anchorAt(), previous.stage(), previous.signal(), false);
        // First independent secure recovery after a miss stays at 2 days.
        int stage = "CORRECT".equals(previous.signal()) ? Math.min(DAYS.length - 1, previous.stage() + 1) : 0;
        return new State(at, at, stage, "CORRECT", false);
    }
}
