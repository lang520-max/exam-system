package com.exam.learning.dto.response;

/** {@code PUT /knowledge/preference} 的返回值。 */
public record PreferenceVO(Long bankId, String category, String selfLevel, Long preferenceVersion) {
}
