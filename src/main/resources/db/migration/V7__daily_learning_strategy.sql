-- Keep V5/V6 checksums. No user history is rewritten; schedules derive from saved attempts.
ALTER TABLE learning_session DROP CHECK ck_learning_session_strategy;
ALTER TABLE learning_session ADD CONSTRAINT ck_learning_session_strategy
    CHECK (strategy IN ('RANDOM', 'RECOMMENDED', 'PAPER', 'DAILY'));
