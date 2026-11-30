package com.exam.learning.ai;

/** 讲解任务状态。UNKNOWN 表示外部调用结果无法确认（可能已计费），不自动重试。 */
public final class LearningAiStatus {

    public static final String PENDING = "PENDING";
    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";

    private LearningAiStatus() {
    }
}
