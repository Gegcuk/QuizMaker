-- Preserve the old writer's column type and record precise starts separately.
ALTER TABLE quiz_generation_provider_usage
    ADD COLUMN precise_started_at TIMESTAMP(6) NULL,
    ADD COLUMN first_conflict_at TIMESTAMP(6) NULL,
    ADD COLUMN conflicting_record_state VARCHAR(16) NULL,
    ADD COLUMN conflicting_provider_llm_tokens BIGINT NULL,
    ALGORITHM=INSTANT;

-- Build both secondary indexes online. Abort if the server cannot allow concurrent writes.
ALTER TABLE quiz_generation_provider_usage
    ADD INDEX idx_qgpu_state_unknown_id (record_state, unknown_at, id),
    ADD INDEX idx_qgpu_first_conflict (first_conflict_at, id),
    ALGORITHM=INPLACE,
    LOCK=NONE;

-- The new columns are NULL on existing rows. Validate subsequent writes without scanning the table.
DELIMITER $$

CREATE TRIGGER qgpu_lifecycle_insert_guard BEFORE INSERT ON quiz_generation_provider_usage
FOR EACH ROW
BEGIN
    IF NEW.execution_fence <= 0 OR (NEW.record_state = 'STARTED' AND NEW.terminal_at IS NOT NULL) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid provider attempt lifecycle';
    END IF;
    IF NOT (
        (NEW.first_conflict_at IS NULL AND NEW.conflicting_record_state IS NULL
            AND NEW.conflicting_provider_llm_tokens IS NULL)
        OR (NEW.first_conflict_at IS NOT NULL AND NEW.record_state IN ('REPORTED', 'MISSING', 'FAILED')
            AND NEW.conflicting_record_state IS NOT NULL
            AND ((NEW.conflicting_record_state = 'REPORTED' AND NEW.conflicting_provider_llm_tokens IS NOT NULL
                    AND NEW.conflicting_provider_llm_tokens >= 0)
                OR (NEW.conflicting_record_state IN ('MISSING', 'FAILED')
                    AND NEW.conflicting_provider_llm_tokens IS NULL))
            AND NOT (NEW.record_state = NEW.conflicting_record_state
                AND (NEW.provider_llm_tokens <=> NEW.conflicting_provider_llm_tokens)))
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid provider attempt conflict evidence';
    END IF;
END$$

CREATE TRIGGER qgpu_lifecycle_update_guard BEFORE UPDATE ON quiz_generation_provider_usage
FOR EACH ROW
BEGIN
    IF NEW.execution_fence <= 0 OR (NEW.record_state = 'STARTED' AND NEW.terminal_at IS NOT NULL) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid provider attempt lifecycle';
    END IF;
    IF NOT (
        (NEW.first_conflict_at IS NULL AND NEW.conflicting_record_state IS NULL
            AND NEW.conflicting_provider_llm_tokens IS NULL)
        OR (NEW.first_conflict_at IS NOT NULL AND NEW.record_state IN ('REPORTED', 'MISSING', 'FAILED')
            AND NEW.conflicting_record_state IS NOT NULL
            AND ((NEW.conflicting_record_state = 'REPORTED' AND NEW.conflicting_provider_llm_tokens IS NOT NULL
                    AND NEW.conflicting_provider_llm_tokens >= 0)
                OR (NEW.conflicting_record_state IN ('MISSING', 'FAILED')
                    AND NEW.conflicting_provider_llm_tokens IS NULL))
            AND NOT (NEW.record_state = NEW.conflicting_record_state
                AND (NEW.provider_llm_tokens <=> NEW.conflicting_provider_llm_tokens)))
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid provider attempt conflict evidence';
    END IF;
END$$

DELIMITER ;
