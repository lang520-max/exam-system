CREATE TABLE IF NOT EXISTS `answer_image` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `record_id` BIGINT NOT NULL,
    `question_id` BIGINT NOT NULL,
    `content_type` VARCHAR(32) NOT NULL,
    `image_data` MEDIUMBLOB NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_answer_image_record_question` (`record_id`, `question_id`),
    CONSTRAINT `fk_answer_image_record` FOREIGN KEY (`record_id`) REFERENCES `exam_record` (`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_answer_image_question` FOREIGN KEY (`question_id`) REFERENCES `question` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE student_answer ADD COLUMN ai_attempts TINYINT NOT NULL DEFAULT 0;
