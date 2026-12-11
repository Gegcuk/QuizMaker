-- Keep existing bulk progress and per-attempt receipts on the original command.
ALTER TABLE assignment_stop_commands
    ADD COLUMN resumes_id BINARY(16) NULL,
    DROP INDEX uq_assignment_bulk_stop,
    DROP COLUMN bulk_assignment_id;

ALTER TABLE assignment_stop_commands
    ADD COLUMN bulk_assignment_id BINARY(16) GENERATED ALWAYS AS
        (IF(operation = 'CANCEL_ALL' AND resumes_id IS NULL, assignment_id, NULL)) STORED,
    ADD UNIQUE KEY uq_assignment_bulk_stop (bulk_assignment_id),
    ADD CONSTRAINT fk_assignment_stop_resume_scope FOREIGN KEY (resumes_id, assignment_id)
        REFERENCES assignment_stop_commands(id, assignment_id),
    ADD CONSTRAINT chk_assignment_stop_resume CHECK (resumes_id IS NULL OR (
        operation = 'CANCEL_ALL' AND resumes_id <> id AND last_attempt_id IS NULL
        AND cancelled_count = 0 AND skipped_count = 0 AND complete = FALSE));

DROP TRIGGER assignment_stop_command_progress_only;
DELIMITER $$
CREATE TRIGGER assignment_stop_command_progress_only BEFORE UPDATE ON assignment_stop_commands
FOR EACH ROW
BEGIN
    IF NOT (NEW.id <=> OLD.id AND NEW.assignment_id <=> OLD.assignment_id
        AND NEW.publication_id <=> OLD.publication_id AND NEW.actor_id <=> OLD.actor_id
        AND NEW.command_id <=> OLD.command_id AND NEW.fingerprint <=> OLD.fingerprint
        AND NEW.operation <=> OLD.operation AND NEW.reason_code <=> OLD.reason_code
        AND NEW.result_version <=> OLD.result_version AND NEW.recorded_at <=> OLD.recorded_at
        AND NEW.resumes_id <=> OLD.resumes_id
        AND NEW.complete >= OLD.complete AND NEW.cancelled_count >= OLD.cancelled_count
        AND NEW.skipped_count >= OLD.skipped_count
        AND (OLD.last_attempt_id IS NULL OR (NEW.last_attempt_id IS NOT NULL AND NEW.last_attempt_id >= OLD.last_attempt_id))
        AND (OLD.complete = FALSE OR (NEW.last_attempt_id <=> OLD.last_attempt_id
            AND NEW.cancelled_count = OLD.cancelled_count AND NEW.skipped_count = OLD.skipped_count))) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment stop command evidence is immutable';
    END IF;
END$$
DELIMITER ;
