package com.exam.learning.dto.request;

import lombok.Data;

/** 主观题自评：对照参考答案给自己打分（0～快照满分，最多两位小数）。 */
@Data
public class SelfGradeRequest {

    /** 字符串形式的两位小数，如 {@code "6.50"} */
    private String awardedScore;

    private Long expectedVersion;
}
