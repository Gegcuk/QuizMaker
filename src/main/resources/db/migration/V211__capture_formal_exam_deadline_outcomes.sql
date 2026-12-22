-- Existing receipts lack the decision-time counts. Keep those outcomes unknown on replay.
ALTER TABLE formal_exam_deadline_commands
    ADD COLUMN extended_attempts BIGINT NULL,
    ADD COLUMN unchanged_attempts BIGINT NULL,
    ADD COLUMN pending_expiry_attempts BIGINT NULL,
    ADD CONSTRAINT chk_deadline_attempt_outcomes CHECK (
        (extended_attempts IS NULL AND unchanged_attempts IS NULL AND pending_expiry_attempts IS NULL)
        OR (include_active = TRUE
            AND extended_attempts IS NOT NULL AND extended_attempts >= 0
            AND unchanged_attempts IS NOT NULL AND unchanged_attempts >= 0
            AND pending_expiry_attempts IS NOT NULL AND pending_expiry_attempts >= 0)
    );
