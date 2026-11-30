ALTER TABLE exam ADD COLUMN closed_exam BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE exam_restricted_question (
    exam_id BIGINT NOT NULL,
    question_id BIGINT NOT NULL,
    PRIMARY KEY (exam_id, question_id),
    CONSTRAINT fk_restricted_exam FOREIGN KEY (exam_id) REFERENCES exam(id) ON DELETE CASCADE,
    CONSTRAINT fk_restricted_question FOREIGN KEY (question_id) REFERENCES question(id)
);
