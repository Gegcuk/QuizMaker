INSERT IGNORE INTO permissions(permission_name,description,resource,action) VALUES
    ('ASSIGNMENT_REVOKE','Stop new starts for an assignment','assignment','revoke'),
    ('ATTEMPT_EMERGENCY_CANCEL','Emergency-cancel assignment attempts','attempt','emergency_cancel');

ALTER TABLE assignment_publication_heads ADD COLUMN revoked_at DATETIME(6) NULL;
ALTER TABLE attempt_assignment_start_binding
    ADD UNIQUE KEY uq_assignment_cancel_binding (assignment_id, attempt_id, assignment_version_id);

CREATE TABLE assignment_stop_commands (
    id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    result_version BIGINT NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    last_attempt_id BINARY(16) NULL,
    cancelled_count BIGINT NOT NULL DEFAULT 0,
    skipped_count BIGINT NOT NULL DEFAULT 0,
    complete BOOLEAN NOT NULL DEFAULT FALSE,
    bulk_assignment_id BINARY(16) GENERATED ALWAYS AS (IF(operation = 'CANCEL_ALL', assignment_id, NULL)) STORED,
    UNIQUE KEY uq_assignment_stop_key (assignment_id, actor_id, command_id),
    UNIQUE KEY uq_assignment_stop_command_scope (id, assignment_id),
    UNIQUE KEY uq_assignment_bulk_stop (bulk_assignment_id),
    FOREIGN KEY (assignment_id, publication_id) REFERENCES assignment_versions(assignment_id, id),
    CHECK (operation IN ('REVOKE','CANCEL_ONE','CANCEL_ALL')),
    CHECK ((operation = 'REVOKE' AND reason_code IS NULL)
        OR (operation <> 'REVOKE' AND reason_code IS NOT NULL
            AND reason_code IN ('INCORRECT_ASSIGNMENT','VERIFIED_TECHNICAL_FAILURE'))),
    CHECK (result_version > 0 AND cancelled_count >= 0 AND skipped_count >= 0 AND complete IN (0,1))
) ENGINE=InnoDB;

DELIMITER $$
CREATE TRIGGER assignment_stop_command_progress_only BEFORE UPDATE ON assignment_stop_commands
FOR EACH ROW
BEGIN
    IF NOT (NEW.id <=> OLD.id AND NEW.assignment_id <=> OLD.assignment_id
        AND NEW.publication_id <=> OLD.publication_id AND NEW.actor_id <=> OLD.actor_id
        AND NEW.command_id <=> OLD.command_id AND NEW.fingerprint <=> OLD.fingerprint
        AND NEW.operation <=> OLD.operation AND NEW.reason_code <=> OLD.reason_code
        AND NEW.result_version <=> OLD.result_version AND NEW.recorded_at <=> OLD.recorded_at
        AND NEW.complete >= OLD.complete AND NEW.cancelled_count >= OLD.cancelled_count
        AND NEW.skipped_count >= OLD.skipped_count
        AND (OLD.last_attempt_id IS NULL OR (NEW.last_attempt_id IS NOT NULL AND NEW.last_attempt_id >= OLD.last_attempt_id))
        AND (OLD.complete = FALSE OR (NEW.last_attempt_id <=> OLD.last_attempt_id
            AND NEW.cancelled_count = OLD.cancelled_count AND NEW.skipped_count = OLD.skipped_count))) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment stop command evidence is immutable';
    END IF;
END$$
DELIMITER ;

CREATE TABLE assignment_stop_attempts (
    stop_id BINARY(16) NOT NULL,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    cancelled BOOLEAN NOT NULL,
    state_version BIGINT NOT NULL,
    audit_id BINARY(16) NULL,
    PRIMARY KEY (stop_id, attempt_id),
    UNIQUE KEY uq_assignment_stop_attempt_audit (audit_id),
    FOREIGN KEY (stop_id, assignment_id) REFERENCES assignment_stop_commands(id, assignment_id),
    FOREIGN KEY (assignment_id, attempt_id, publication_id)
        REFERENCES attempt_assignment_start_binding(assignment_id, attempt_id, assignment_version_id),
    CHECK (state_version > 0 AND cancelled IN (0,1) AND (cancelled = (audit_id IS NOT NULL)))
) ENGINE=InnoDB;

CREATE TRIGGER assignment_stop_attempt_no_update BEFORE UPDATE ON assignment_stop_attempts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment cancellation receipt is immutable';

ALTER TABLE attempt_lifecycle_state
    DROP CHECK chk_attempt_lifecycle_tuple,
    DROP CHECK chk_attempt_lifecycle_times,
    ADD CONSTRAINT chk_attempt_lifecycle_tuple CHECK (
        (CAST(execution_state AS BINARY) = 'CREATED' AND CAST(answer_collection_state AS BINARY) = 'NOT_STARTED') OR
        (CAST(execution_state AS BINARY) = 'IN_PROGRESS' AND CAST(answer_collection_state AS BINARY) IN ('NOT_STARTED','IN_PROGRESS')) OR
        (CAST(execution_state AS BINARY) IN ('SUBMITTED','CANCELLED') AND CAST(answer_collection_state AS BINARY) = 'COMPLETE')
    ),
    ADD CONSTRAINT chk_attempt_lifecycle_times CHECK (
        updated_at >= created_at AND
        ((execution_state = 'CREATED' AND started_at IS NULL AND submitted_at IS NULL) OR
         (execution_state IN ('IN_PROGRESS','CANCELLED') AND started_at IS NOT NULL AND submitted_at IS NULL
          AND started_at >= created_at AND started_at <= updated_at) OR
         (execution_state = 'SUBMITTED' AND started_at IS NOT NULL AND submitted_at IS NOT NULL
          AND started_at >= created_at AND submitted_at >= started_at AND submitted_at <= updated_at))
    );

ALTER TABLE attempt_trace_event
    DROP CHECK chk_trace_event_type,
    DROP CHECK chk_trace_event_actor,
    DROP CHECK chk_trace_event_reason,
    DROP CHECK chk_trace_event_transition,
    ADD CONSTRAINT chk_trace_event_type CHECK (CAST(event_type AS BINARY) IN
       ('ATTEMPT_STARTED','FORM_CREATED','QUESTION_DELIVERED','ANSWER_SUBMITTED','ANSWER_LOCKED',
        'ATTEMPT_SUBMITTED','AUTOMATIC_GRADE_PRODUCED','RESULT_RELEASED','DRAFT_SAVED','DRAFT_DELETED',
        'ITEM_NAVIGATED','ATTEMPT_EXPIRED','BRANCH_DECIDED','ATTEMPT_CANCELLED')),
    ADD CONSTRAINT chk_trace_event_actor CHECK (CAST(actor_type AS BINARY) IN ('PARTICIPANT','SYSTEM','OPERATOR')),
    ADD CONSTRAINT chk_trace_event_reason CHECK (CAST(reason_code AS BINARY) IN
       ('ACCEPTED','MATERIALIZED','DELIVERED','LOCKED','SUBMITTED','GRADED','RELEASED','SAVED','DELETED',
        'NAVIGATED','EXPIRED','CANCELLED')),
    ADD CONSTRAINT chk_trace_event_transition CHECK (
      (from_execution IS NULL AND from_answers IS NULL AND to_execution IS NULL AND to_answers IS NULL) OR
      (from_execution IS NOT NULL AND from_answers IS NOT NULL AND to_execution IS NOT NULL AND to_answers IS NOT NULL AND
       ((CAST(from_execution AS BINARY) = 'CREATED' AND CAST(from_answers AS BINARY) = 'NOT_STARTED') OR
        (CAST(from_execution AS BINARY) = 'IN_PROGRESS' AND CAST(from_answers AS BINARY) IN ('NOT_STARTED','IN_PROGRESS')) OR
        (CAST(from_execution AS BINARY) = 'SUBMITTED' AND CAST(from_answers AS BINARY) = 'COMPLETE')) AND
       ((CAST(to_execution AS BINARY) = 'CREATED' AND CAST(to_answers AS BINARY) = 'NOT_STARTED') OR
        (CAST(to_execution AS BINARY) = 'IN_PROGRESS' AND CAST(to_answers AS BINARY) IN ('NOT_STARTED','IN_PROGRESS')) OR
        (CAST(to_execution AS BINARY) IN ('SUBMITTED','CANCELLED') AND CAST(to_answers AS BINARY) = 'COMPLETE')))
    );
