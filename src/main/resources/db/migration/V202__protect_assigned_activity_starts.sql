-- Census committed assignment starts even if their notice was lost in a partial restore.
-- Reject duplicate or unclassified history before making persistent schema changes.
CREATE TEMPORARY TABLE completion_activity_start_census (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_version_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    UNIQUE KEY uq_completion_census_participant (assignment_version_id, participant_id)
) ENGINE=InnoDB;

INSERT INTO completion_activity_start_census (attempt_id, assignment_version_id, participant_id)
SELECT b.attempt_id, b.assignment_version_id,
       CASE WHEN s.schema_version = 1 AND BINARY s.subject_type = 'AUTHENTICATED_USER' THEN s.user_id END
FROM attempt_assignment_start_binding b
JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
WHERE BINARY v.preset_id='ASSIGNED_COMPLETION_ACTIVITY';

CREATE INDEX ix_assignment_start_version ON attempt_assignment_start_binding(assignment_version_id);

CREATE TABLE attempt_assigned_activity_entrant (
    assignment_version_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    PRIMARY KEY (assignment_version_id, participant_id),
    UNIQUE KEY uq_completion_assignment_attempt (attempt_id),
    CONSTRAINT fk_completion_assignment_version FOREIGN KEY (assignment_version_id) REFERENCES assignment_versions(id),
    CONSTRAINT fk_completion_assignment_binding FOREIGN KEY (attempt_id) REFERENCES attempt_assignment_start_binding(attempt_id),
    CONSTRAINT fk_completion_assignment_subject FOREIGN KEY (participant_id, attempt_id)
        REFERENCES attempt_participant_subject(user_id, attempt_id)
) ENGINE=InnoDB;

INSERT INTO attempt_assigned_activity_entrant (assignment_version_id, participant_id, attempt_id)
SELECT assignment_version_id, participant_id, attempt_id FROM completion_activity_start_census;

DROP TEMPORARY TABLE completion_activity_start_census;

DELIMITER $$
CREATE TRIGGER assigned_activity_notice_bound_no_update BEFORE UPDATE ON attempt_assigned_activity_notice
FOR EACH ROW
BEGIN
    IF OLD.attempt_id IS NOT NULL AND NOT (
        NEW.id <=> OLD.id AND NEW.assignment_version_id <=> OLD.assignment_version_id
        AND NEW.participant_id <=> OLD.participant_id AND NEW.presented_at <=> OLD.presented_at
        AND NEW.attempt_id <=> OLD.attempt_id AND NEW.start_state_version <=> OLD.start_state_version
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Bound assigned activity notice is immutable';
    END IF;
END$$

CREATE TRIGGER assigned_activity_notice_bound_no_delete BEFORE DELETE ON attempt_assigned_activity_notice
FOR EACH ROW
BEGIN
    IF OLD.attempt_id IS NOT NULL THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Bound assigned activity notice is immutable';
    END IF;
END$$
DELIMITER ;
