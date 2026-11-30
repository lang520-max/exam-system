package com.exam.learning.persistence.row;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class ReviewAttemptRow {
    private Long itemId;
    private Long questionId;
    private String questionVersionHash;
    private String verdict;
    private String confidence;
    private LocalDateTime submittedAt;
}
