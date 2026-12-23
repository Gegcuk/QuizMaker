ALTER TABLE learning_retention_request
    ADD COLUMN started_at DATETIME(6) NULL,
    ADD INDEX ix_learning_retention_pending (completed_at, started_at);

-- Every committed V217 request begins with its position-zero receipt in the same transaction.
UPDATE learning_retention_request r
JOIN learning_retention_step s ON s.request_id=r.request_id AND s.position=0
SET r.started_at=s.recorded_at;

ALTER TABLE learning_retention_replay
    ADD COLUMN receipt_position BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_learning_retention_replay_position CHECK (receipt_position >= 0);
