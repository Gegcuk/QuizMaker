INSERT INTO permissions(permission_name,description,resource,action) VALUES
    ('ASSIGNMENT_EXTEND_DEADLINE','Extend the closing time of a formal exam','assignment','extend_deadline'),
    ('ATTEMPT_EXTEND_TIME','Extend the personal time of a formal exam attempt','attempt','extend_time');

CREATE TABLE formal_exam_deadline_commands (
    id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NULL,
    expected_version BIGINT NOT NULL,
    include_active BOOLEAN NOT NULL,
    reason VARCHAR(256) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    previous_limit DATETIME(6) NOT NULL,
    requested_limit DATETIME(6) NOT NULL,
    exam_close DATETIME(6) NOT NULL,
    earliest_release DATETIME(6) NOT NULL,
    attempt_deadline DATETIME(6) NULL,
    UNIQUE KEY uq_formal_deadline_command (assignment_id,actor_id,command_id),
    UNIQUE KEY uq_formal_deadline_version (assignment_id,expected_version),
    KEY ix_formal_deadline_publication (assignment_id,publication_id,attempt_id,expected_version),
    KEY ix_formal_deadline_release (assignment_id,attempt_id,exam_close),
    FOREIGN KEY (assignment_id,publication_id) REFERENCES assignment_versions(assignment_id,id),
    FOREIGN KEY (assignment_id,attempt_id,publication_id)
        REFERENCES attempt_assignment_start_binding(assignment_id,attempt_id,assignment_version_id),
    CHECK (expected_version > 0 AND recorded_at < previous_limit AND previous_limit < requested_limit),
    CHECK (recorded_at < exam_close AND earliest_release >= exam_close),
    CHECK (include_active IN (0,1) AND ((attempt_id IS NULL AND attempt_deadline IS NULL AND exam_close=requested_limit)
        OR (attempt_id IS NOT NULL AND include_active=FALSE AND attempt_deadline IS NOT NULL
            AND attempt_deadline<=exam_close)))
) ENGINE=InnoDB;

CREATE TABLE formal_exam_attempt_deadlines (
    attempt_id BINARY(16) NOT NULL,
    revision BIGINT NOT NULL,
    decision_id BINARY(16) NOT NULL,
    previous_deadline DATETIME(6) NOT NULL,
    personal_deadline DATETIME(6) NOT NULL,
    assignment_deadline DATETIME(6) NOT NULL,
    effective_deadline DATETIME(6) NOT NULL,
    PRIMARY KEY (attempt_id,revision),
    UNIQUE KEY uq_formal_deadline_adjustment (decision_id,attempt_id),
    FOREIGN KEY (attempt_id) REFERENCES attempt_timing(attempt_id),
    FOREIGN KEY (decision_id) REFERENCES formal_exam_deadline_commands(id),
    CHECK (revision>0 AND previous_deadline<=effective_deadline
        AND effective_deadline=LEAST(personal_deadline,assignment_deadline))
) ENGINE=InnoDB;

CREATE TRIGGER formal_exam_deadline_command_no_update BEFORE UPDATE ON formal_exam_deadline_commands
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Deadline command evidence is immutable';
CREATE TRIGGER formal_exam_attempt_deadline_no_update BEFORE UPDATE ON formal_exam_attempt_deadlines
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt deadline evidence is immutable';

-- Keep the configured schedule immutable; only the pending wake-up time may be deferred.
ALTER TABLE attempt_scheduled_release DROP CHECK chk_scheduled_state,
    ADD CONSTRAINT chk_scheduled_state CHECK (
        (work_state='PENDING' AND failures=0 AND last_failure IS NULL AND next_at IS NOT NULL AND next_at>=due_at) OR
        (work_state='RETRY' AND failures BETWEEN 1 AND 3 AND last_failure IS NOT NULL AND next_at IS NOT NULL AND next_at>=due_at) OR
        (work_state='REVIEW' AND failures BETWEEN 1 AND 4 AND last_failure IS NOT NULL AND next_at IS NULL) OR
        (work_state='RELEASED' AND next_at IS NULL));
