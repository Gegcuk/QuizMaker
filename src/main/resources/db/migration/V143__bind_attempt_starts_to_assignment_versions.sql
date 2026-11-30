CREATE TABLE attempt_assignment_start_binding (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_id BINARY(16) NOT NULL,
    assignment_version_id BINARY(16) NOT NULL,
    CONSTRAINT fk_assignment_start_subject FOREIGN KEY (attempt_id)
        REFERENCES attempt_participant_subject(attempt_id),
    CONSTRAINT fk_assignment_start_version FOREIGN KEY (assignment_id, assignment_version_id)
        REFERENCES assignment_versions(assignment_id, id)
) ENGINE=InnoDB;
