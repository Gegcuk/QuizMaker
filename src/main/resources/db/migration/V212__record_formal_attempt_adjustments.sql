INSERT INTO permissions(permission_name,description,resource,action) VALUES
    ('ASSIGNMENT_MANAGE_ATTEMPTS','Restore or grant attempts for a formal exam','assignment','manage_attempts'),
    ('ATTEMPT_RESTORE_PLATFORM_FAULT','Restore a formal exam attempt lost to a verified platform fault','attempt','restore_platform_fault');

CREATE TABLE formal_attempt_adjustments (
    id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    learner_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    schema_version INT NOT NULL,
    expected_version BIGINT NOT NULL,
    amount BIGINT NOT NULL,
    restored_attempt_id BINARY(16) NULL,
    restored_publication_id BINARY(16) NULL,
    incident_reference VARCHAR(128) NULL,
    reason VARCHAR(256) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    remaining_attempts BIGINT NOT NULL,
    UNIQUE KEY uq_formal_adjustment_command (assignment_id,actor_id,command_id),
    UNIQUE KEY uq_formal_restored_attempt (restored_attempt_id),
    KEY ix_formal_adjustment_learner (assignment_id,learner_id),
    FOREIGN KEY (assignment_id,publication_id) REFERENCES assignment_versions(assignment_id,id),
    FOREIGN KEY (assignment_id,restored_attempt_id,restored_publication_id)
        REFERENCES attempt_assignment_start_binding(assignment_id,attempt_id,assignment_version_id),
    CHECK (schema_version>0 AND expected_version>0 AND amount>0 AND remaining_attempts>=0),
    CHECK ((restored_attempt_id IS NULL AND restored_publication_id IS NULL AND incident_reference IS NULL)
        OR (restored_attempt_id IS NOT NULL AND restored_publication_id IS NOT NULL
            AND incident_reference IS NOT NULL AND CHAR_LENGTH(incident_reference)>0 AND amount=1))
) ENGINE=InnoDB;

CREATE TRIGGER formal_attempt_adjustment_no_update BEFORE UPDATE ON formal_attempt_adjustments
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt adjustment evidence is immutable';
