package com.exam.learning.dto.request;

import lombok.Data;

/** 信心标记：蒙对 / 没把握 / 未额外标记。只影响表现权重，不改分数。 */
@Data
public class ConfidenceRequest {

    /** NORMAL / UNSURE / GUESSED */
    private String confidence;

    private Long expectedVersion;
}
