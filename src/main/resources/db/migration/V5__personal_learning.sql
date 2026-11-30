-- 新学习模块：增量建表，不修改正式考试记录及题库，不回填历史自由练习数据。
-- DATETIME 均为 Asia/Shanghai；应用显式转换为带 +08:00 的 API 时间。
-- 生产数据库应沿用现有 InnoDB / utf8mb4 默认设置。

CREATE TABLE learning_session (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    bank_id BIGINT NOT NULL,
    mode VARCHAR(16) NOT NULL,
    strategy VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    create_request_id VARCHAR(36) NOT NULL,
    create_payload_hash CHAR(64) NOT NULL,
    penalty_ratio DECIMAL(5,4) NOT NULL DEFAULT 0,
    score_rule_version VARCHAR(40) NOT NULL,
    recommendation_rule_version VARCHAR(40) NOT NULL,
    filter_json LONGTEXT NOT NULL,
    requested_count INT NOT NULL,
    actual_count INT NOT NULL,
    full_score DECIMAL(10,2) NOT NULL,
    known_score DECIMAL(10,2) NOT NULL DEFAULT 0,
    pending_count INT NOT NULL DEFAULT 0,
    score_finalized TINYINT NOT NULL DEFAULT 0,
    duration_seconds INT DEFAULT NULL,
    started_at DATETIME(3) NOT NULL,
    deadline_at DATETIME(3) DEFAULT NULL,
    finished_at DATETIME(3) DEFAULT NULL,
    updated_at DATETIME(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_session_request UNIQUE (user_id, create_request_id),
    CONSTRAINT uk_learning_session_owner UNIQUE (id, user_id),
    CONSTRAINT ck_learning_session_mode CHECK (mode IN ('FREE', 'SIMULATION')),
    CONSTRAINT ck_learning_session_strategy CHECK (strategy IN ('RANDOM', 'RECOMMENDED', 'PAPER')),
    CONSTRAINT ck_learning_session_status CHECK (status IN ('ACTIVE', 'FINISHED', 'ABANDONED')),
    CONSTRAINT ck_learning_session_ratio CHECK (penalty_ratio >= 0 AND penalty_ratio <= 1),
    CONSTRAINT ck_learning_session_free_ratio CHECK (mode <> 'FREE' OR penalty_ratio = 0),
    CONSTRAINT ck_learning_session_count CHECK (actual_count > 0 AND actual_count <= 200)
);
CREATE INDEX idx_learning_session_user_started ON learning_session (user_id, started_at);
CREATE INDEX idx_learning_session_deadline ON learning_session (status, deadline_at);

CREATE TABLE learning_session_item (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    position_no INT NOT NULL,
    question_id BIGINT NOT NULL,
    bank_id BIGINT NOT NULL,
    category VARCHAR(50) DEFAULT NULL,
    question_type TINYINT NOT NULL,
    difficulty TINYINT NOT NULL,
    snapshot_json LONGTEXT NOT NULL,
    snapshot_hash CHAR(64) NOT NULL,
    question_version_hash CHAR(64) NOT NULL,
    full_score DECIMAL(10,2) NOT NULL,
    recommendation_reason VARCHAR(24) NOT NULL,
    draft_answer LONGTEXT DEFAULT NULL,
    submitted_answer LONGTEXT DEFAULT NULL,
    submission_request_id VARCHAR(36) DEFAULT NULL,
    submission_payload_hash CHAR(64) DEFAULT NULL,
    confidence VARCHAR(16) NOT NULL DEFAULT 'NORMAL',
    verdict VARCHAR(16) DEFAULT NULL,
    grading_source VARCHAR(16) DEFAULT NULL,
    awarded_score DECIMAL(10,2) DEFAULT NULL,
    signed_score DECIMAL(10,2) DEFAULT NULL,
    submitted_at DATETIME(3) DEFAULT NULL,
    evaluated_at DATETIME(3) DEFAULT NULL,
    updated_at DATETIME(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_item_position UNIQUE (session_id, position_no),
    CONSTRAINT uk_learning_item_question UNIQUE (session_id, question_id),
    CONSTRAINT uk_learning_item_owner UNIQUE (id, user_id),
    CONSTRAINT fk_learning_item_session FOREIGN KEY (session_id, user_id) REFERENCES learning_session (id, user_id),
    CONSTRAINT ck_learning_item_type CHECK (question_type >= 0 AND question_type <= 4),
    CONSTRAINT ck_learning_item_confidence CHECK (confidence IN ('NORMAL', 'UNSURE', 'GUESSED')),
    CONSTRAINT ck_learning_item_verdict CHECK (verdict IS NULL OR verdict IN ('CORRECT', 'WRONG', 'PARTIAL', 'UNANSWERED', 'PENDING')),
    CONSTRAINT ck_learning_item_score CHECK (full_score > 0)
);
CREATE INDEX idx_learning_item_user_knowledge ON learning_session_item (user_id, bank_id, category, submitted_at);
CREATE INDEX idx_learning_item_user_question ON learning_session_item (user_id, question_id, submitted_at);

CREATE TABLE learning_knowledge_preference (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    bank_id BIGINT NOT NULL,
    category VARCHAR(50) NOT NULL,
    self_level VARCHAR(16) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_preference UNIQUE (user_id, bank_id, category),
    CONSTRAINT ck_learning_preference_level CHECK (self_level IN ('UNFAMILIAR', 'REVIEW', 'FAMILIAR'))
);

-- AI 讲解只缓存建议，不回写题目判分；额度扣除与创建请求放在同一短事务。
CREATE TABLE learning_ai_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    parent_request_id BIGINT DEFAULT NULL,
    request_id VARCHAR(36) NOT NULL,
    user_message VARCHAR(1000) NOT NULL,
    input_hash CHAR(64) NOT NULL,
    model VARCHAR(100) NOT NULL,
    prompt_version VARCHAR(40) NOT NULL,
    status VARCHAR(16) NOT NULL,
    response_json LONGTEXT DEFAULT NULL,
    failure_code VARCHAR(40) DEFAULT NULL,
    prompt_tokens BIGINT DEFAULT NULL,
    completion_tokens BIGINT DEFAULT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_learning_ai_request UNIQUE (user_id, request_id),
    CONSTRAINT uk_learning_ai_owner UNIQUE (id, user_id),
    CONSTRAINT fk_learning_ai_item FOREIGN KEY (item_id, user_id) REFERENCES learning_session_item (id, user_id),
    CONSTRAINT fk_learning_ai_parent FOREIGN KEY (parent_request_id, user_id) REFERENCES learning_ai_request (id, user_id),
    CONSTRAINT ck_learning_ai_status CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'UNKNOWN'))
);
CREATE INDEX idx_learning_ai_cache ON learning_ai_request (user_id, input_hash, status);
CREATE INDEX idx_learning_ai_recent ON learning_ai_request (user_id, created_at);

CREATE TABLE learning_ai_daily_quota (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    quota_date DATE NOT NULL,
    reserved_calls INT NOT NULL DEFAULT 0,
    prompt_tokens BIGINT NOT NULL DEFAULT 0,
    completion_tokens BIGINT NOT NULL DEFAULT 0,
    updated_at DATETIME(3) NOT NULL,
    CONSTRAINT uk_learning_ai_quota UNIQUE (user_id, quota_date),
    CONSTRAINT ck_learning_ai_quota CHECK (reserved_calls >= 0 AND prompt_tokens >= 0 AND completion_tokens >= 0)
);
