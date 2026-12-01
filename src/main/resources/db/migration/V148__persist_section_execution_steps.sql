ALTER TABLE attempt_command_receipt DROP CHECK chk_receipt_operation,
    ADD CONSTRAINT chk_receipt_operation CHECK (CAST(operation AS BINARY) IN
        ('START','NAVIGATE_TO_ITEM','SUBMIT_ANSWER','SUBMIT_ATTEMPT','SAVE_DRAFT','DELETE_DRAFT',
         'SUBMIT_SECTION','CONTINUE_SECTION'));

-- The step history survives receipt expiry. New sectioned attempts have an implicit first
-- active section at version zero. Existing flat attempts require no rows or backfill.
CREATE TABLE attempt_section_step (
    attempt_id BINARY(16) NOT NULL,
    section_version BIGINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    form_id BINARY(16) NOT NULL,
    section_id BINARY(16) NOT NULL,
    transition_kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    phase VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    closed_count INT NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    PRIMARY KEY (attempt_id,section_version),
    UNIQUE KEY uq_section_step_command (command_id),
    CONSTRAINT fk_section_step_attempt FOREIGN KEY (attempt_id) REFERENCES attempt_lifecycle_state(attempt_id),
    CONSTRAINT fk_section_step_binding FOREIGN KEY (attempt_id,form_id) REFERENCES attempt_trace_stream(attempt_id,form_id),
    CONSTRAINT fk_section_step_form FOREIGN KEY (form_id,section_id) REFERENCES attempt_form_section(form_id,section_id),
    CONSTRAINT chk_section_step_version CHECK (section_version > 0 AND closed_count >= 0),
    CONSTRAINT chk_section_step_transition CHECK (
        (transition_kind='OPENED' AND phase='ACTIVE')
        OR (transition_kind='SUBMITTED' AND phase IN ('WAITING','COMPLETE'))
        OR (transition_kind='EXPIRED' AND phase IN ('WAITING','TERMINAL_REQUIRED'))
        OR (transition_kind='TERMINAL_DUE' AND phase='TERMINAL_REQUIRED'))
) ENGINE=InnoDB;

CREATE TRIGGER section_step_no_update BEFORE UPDATE ON attempt_section_step
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable section transition';
