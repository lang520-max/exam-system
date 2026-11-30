-- ============================================================================
--  个人刷题 V1：H2（MODE=MySQL）补充 schema
--
--  与 db/migration/V5__personal_learning.sql 同结构，但做了两处 H2 化处理：
--    1. 全部 CREATE TABLE / CREATE INDEX 带 IF NOT EXISTS —— dev 档是文件库，
--       每次启动都会重新执行本文件；直接重复执行 Flyway 脚本会因「表已存在」失败。
--    2. 不写内联 COMMENT / ENGINE 等 MySQL 专有语法（沿用 schema-h2.sql 的风格，
--       说明性内容写在列上方的注释里）。
--
--  生产环境仍然只走 Flyway（V5），本文件不参与生产启动。
-- ============================================================================

CREATE TABLE IF NOT EXISTS learning_session (
    id                          BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id                     BIGINT       NOT NULL,
    bank_id                     BIGINT       NOT NULL,
    -- FREE-自由练题 / SIMULATION-模拟练习
    mode                        VARCHAR(16)  NOT NULL,
    -- RANDOM-随机 / RECOMMENDED-推荐 / PAPER-完整卷
    strategy                    VARCHAR(16)  NOT NULL,
    -- ACTIVE / FINISHED / ABANDONED
    status                      VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    -- 创建幂等键：前端生成，(user_id, create_request_id) 唯一
    create_request_id           VARCHAR(36)  NOT NULL,
    -- 规范化请求体的 SHA-256：同 ID 换内容必须 409
    create_payload_hash         CHAR(64)     NOT NULL,
    -- 答错扣分比例（0.5 = 50%）；FREE 恒为 0
    penalty_ratio               DECIMAL(5,4) NOT NULL DEFAULT 0,
    score_rule_version          VARCHAR(40)  NOT NULL,
    recommendation_rule_version VARCHAR(40)  NOT NULL,
    filter_json                 LONGTEXT     NOT NULL,
    requested_count             INT          NOT NULL,
    actual_count                INT          NOT NULL,
    full_score                  DECIMAL(10,2) NOT NULL,
    known_score                 DECIMAL(10,2) NOT NULL DEFAULT 0,
    pending_count               INT          NOT NULL DEFAULT 0,
    score_finalized             TINYINT      NOT NULL DEFAULT 0,
    duration_seconds            INT          DEFAULT NULL,
    started_at                  TIMESTAMP(3) NOT NULL,
    deadline_at                 TIMESTAMP(3) DEFAULT NULL,
    finished_at                 TIMESTAMP(3) DEFAULT NULL,
    updated_at                  TIMESTAMP(3) NOT NULL,
    version                     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_session_request UNIQUE (user_id, create_request_id),
    -- 供 item / ai 的复合外键引用，同时保证「会话 id + 所有者」这一对始终一致
    CONSTRAINT uk_learning_session_owner UNIQUE (id, user_id),
    CONSTRAINT ck_learning_session_mode CHECK (mode IN ('FREE', 'SIMULATION')),
    CONSTRAINT ck_learning_session_strategy CHECK (strategy IN ('RANDOM', 'RECOMMENDED', 'PAPER', 'DAILY')),
    CONSTRAINT ck_learning_session_status CHECK (status IN ('ACTIVE', 'FINISHED', 'ABANDONED')),
    CONSTRAINT ck_learning_session_ratio CHECK (penalty_ratio >= 0 AND penalty_ratio <= 1),
    -- 自由练题不允许扣分：比例只能是 0
    CONSTRAINT ck_learning_session_free_ratio CHECK (mode <> 'FREE' OR penalty_ratio = 0),
    CONSTRAINT ck_learning_session_count CHECK (actual_count > 0 AND actual_count <= 200)
);

CREATE INDEX IF NOT EXISTS idx_learning_session_user_started ON learning_session (user_id, started_at);
CREATE INDEX IF NOT EXISTS idx_learning_session_deadline ON learning_session (status, deadline_at);

CREATE TABLE IF NOT EXISTS learning_session_item (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id              BIGINT       NOT NULL,
    user_id                 BIGINT       NOT NULL,
    position_no             INT          NOT NULL,
    question_id             BIGINT       NOT NULL,
    bank_id                 BIGINT       NOT NULL,
    category                VARCHAR(50)  DEFAULT NULL,
    question_type           TINYINT      NOT NULL,
    difficulty              TINYINT      NOT NULL,
    -- 完整题目快照（规范 JSON）：源题改动/删除都不影响历史判分
    snapshot_json           LONGTEXT     NOT NULL,
    snapshot_hash           CHAR(64)     NOT NULL,
    -- 只哈希题目内容，改分值不改变它
    question_version_hash   CHAR(64)     NOT NULL,
    full_score              DECIMAL(10,2) NOT NULL,
    recommendation_reason   VARCHAR(24)  NOT NULL,
    draft_answer            LONGTEXT     DEFAULT NULL,
    submitted_answer        LONGTEXT     DEFAULT NULL,
    submission_request_id   VARCHAR(36)  DEFAULT NULL,
    submission_payload_hash CHAR(64)     DEFAULT NULL,
    confidence              VARCHAR(16)  NOT NULL DEFAULT 'NORMAL',
    verdict                 VARCHAR(16)  DEFAULT NULL,
    grading_source          VARCHAR(16)  DEFAULT NULL,
    awarded_score           DECIMAL(10,2) DEFAULT NULL,
    signed_score            DECIMAL(10,2) DEFAULT NULL,
    submitted_at            TIMESTAMP(3) DEFAULT NULL,
    evaluated_at            TIMESTAMP(3) DEFAULT NULL,
    updated_at              TIMESTAMP(3) NOT NULL,
    version                 BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_item_position UNIQUE (session_id, position_no),
    CONSTRAINT uk_learning_item_question UNIQUE (session_id, question_id),
    CONSTRAINT uk_learning_item_owner UNIQUE (id, user_id),
    CONSTRAINT fk_learning_item_session FOREIGN KEY (session_id, user_id)
        REFERENCES learning_session (id, user_id),
    CONSTRAINT ck_learning_item_type CHECK (question_type >= 0 AND question_type <= 4),
    CONSTRAINT ck_learning_item_confidence CHECK (confidence IN ('NORMAL', 'UNSURE', 'GUESSED')),
    CONSTRAINT ck_learning_item_verdict CHECK (verdict IS NULL
        OR verdict IN ('CORRECT', 'WRONG', 'PARTIAL', 'UNANSWERED', 'PENDING')),
    CONSTRAINT ck_learning_item_score CHECK (full_score > 0)
);

CREATE INDEX IF NOT EXISTS idx_learning_item_user_knowledge
    ON learning_session_item (user_id, bank_id, category, submitted_at);
CREATE INDEX IF NOT EXISTS idx_learning_item_user_question
    ON learning_session_item (user_id, question_id, submitted_at);

CREATE TABLE IF NOT EXISTS learning_knowledge_preference (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id     BIGINT       NOT NULL,
    bank_id     BIGINT       NOT NULL,
    category    VARCHAR(50)  NOT NULL,
    -- UNFAMILIAR-不会 / REVIEW-需要巩固 / FAMILIAR-比较熟悉（无记录才是 UNSET）
    self_level  VARCHAR(16)  NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_learning_preference UNIQUE (user_id, bank_id, category),
    CONSTRAINT ck_learning_preference_level CHECK (self_level IN ('UNFAMILIAR', 'REVIEW', 'FAMILIAR'))
);

CREATE TABLE IF NOT EXISTS learning_ai_request (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id           BIGINT        NOT NULL,
    item_id           BIGINT        NOT NULL,
    parent_request_id BIGINT        DEFAULT NULL,
    request_id        VARCHAR(36)   NOT NULL,
    user_message      VARCHAR(1000) NOT NULL,
    input_hash        CHAR(64)      NOT NULL,
    model             VARCHAR(100)  NOT NULL,
    prompt_version    VARCHAR(40)   NOT NULL,
    -- PENDING / RUNNING / SUCCEEDED / FAILED / UNKNOWN
    status            VARCHAR(16)   NOT NULL,
    response_json     LONGTEXT      DEFAULT NULL,
    failure_code      VARCHAR(40)   DEFAULT NULL,
    prompt_tokens     BIGINT        DEFAULT NULL,
    completion_tokens BIGINT        DEFAULT NULL,
    created_at        TIMESTAMP(3)  NOT NULL,
    updated_at        TIMESTAMP(3)  NOT NULL,
    CONSTRAINT uk_learning_ai_request UNIQUE (user_id, request_id),
    CONSTRAINT uk_learning_ai_owner UNIQUE (id, user_id),
    CONSTRAINT fk_learning_ai_item FOREIGN KEY (item_id, user_id)
        REFERENCES learning_session_item (id, user_id),
    CONSTRAINT fk_learning_ai_parent FOREIGN KEY (parent_request_id, user_id)
        REFERENCES learning_ai_request (id, user_id),
    CONSTRAINT ck_learning_ai_status CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'UNKNOWN'))
);

CREATE INDEX IF NOT EXISTS idx_learning_ai_cache ON learning_ai_request (user_id, input_hash, status);
CREATE INDEX IF NOT EXISTS idx_learning_ai_recent ON learning_ai_request (user_id, created_at);

CREATE TABLE IF NOT EXISTS learning_ai_daily_quota (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id           BIGINT       NOT NULL,
    quota_date        DATE         NOT NULL,
    reserved_calls    INT          NOT NULL DEFAULT 0,
    prompt_tokens     BIGINT       NOT NULL DEFAULT 0,
    completion_tokens BIGINT       NOT NULL DEFAULT 0,
    updated_at        TIMESTAMP(3) NOT NULL,
    CONSTRAINT uk_learning_ai_quota UNIQUE (user_id, quota_date),
    CONSTRAINT ck_learning_ai_quota CHECK (reserved_calls >= 0 AND prompt_tokens >= 0
        AND completion_tokens >= 0)
);

-- Bind every client request id, including cache hits and in-flight deduplication.
-- V5 is already deployed; leave its checksum unchanged.
CREATE TABLE IF NOT EXISTS learning_ai_request_key (
    user_id BIGINT NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    job_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, request_id),
    CONSTRAINT fk_learning_ai_key_owner FOREIGN KEY (job_id, user_id)
        REFERENCES learning_ai_request (id, user_id) ON DELETE CASCADE
);

ALTER TABLE learning_session DROP CONSTRAINT IF EXISTS ck_learning_session_strategy;
ALTER TABLE learning_session ADD CONSTRAINT ck_learning_session_strategy CHECK (strategy IN ('RANDOM','RECOMMENDED','PAPER','DAILY'));
