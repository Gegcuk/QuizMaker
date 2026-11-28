-- Preserve the record-state vocabulary for older writers. STARTED with unknown_at
-- is an unresolved outcome. A late terminal report retains the marker for audit.
ALTER TABLE quiz_generation_provider_usage
    ADD COLUMN execution_fence BIGINT NULL,
    ADD COLUMN unknown_at TIMESTAMP(6) NULL,
    ADD COLUMN terminal_at TIMESTAMP(6) NULL,
    ALGORITHM=INSTANT;
