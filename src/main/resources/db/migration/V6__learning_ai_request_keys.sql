-- Bind every client request id, including cache hits and in-flight deduplication.
-- V5 is already deployed; leave its checksum unchanged.
CREATE TABLE learning_ai_request_key (
    user_id BIGINT NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    job_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, request_id),
    CONSTRAINT fk_learning_ai_key_owner FOREIGN KEY (job_id, user_id)
        REFERENCES learning_ai_request (id, user_id) ON DELETE CASCADE
);
INSERT INTO learning_ai_request_key (user_id, request_id, job_id)
SELECT user_id, request_id, id FROM learning_ai_request;
