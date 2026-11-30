package com.exam.dto.request;

import jakarta.validation.constraints.NotNull;

public record ExamFaceVerificationForm(@NotNull(message = "请指定是否要求人脸核验") Boolean required) {
}
