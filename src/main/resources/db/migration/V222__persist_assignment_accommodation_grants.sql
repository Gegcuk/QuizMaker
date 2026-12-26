INSERT INTO permissions (permission_name, description, resource, action) VALUES
    ('ASSIGNMENT_MANAGE_ACCOMMODATIONS', 'Manage scoped examination accommodations', 'assignment', 'manage_accommodations');

CREATE TABLE assignment_accommodation_grant_versions (
    grant_id BINARY(16) NOT NULL,
    grant_version BIGINT NOT NULL,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    quiz_revision_id BINARY(16) NOT NULL,
    organization_id BINARY(16) NULL,
    learner_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    command_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(12) NOT NULL,
    overlay_version INT NOT NULL,
    overlay_code VARCHAR(16) NOT NULL,
    effective_from DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    reason_code VARCHAR(32) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (assignment_id, grant_id, grant_version),
    UNIQUE KEY uq_accommodation_command (assignment_id, actor_id, command_id),
    KEY ix_accommodation_learner (assignment_id, publication_id, learner_id, overlay_code, grant_id, grant_version),
    FOREIGN KEY (assignment_id, publication_id) REFERENCES assignment_versions (assignment_id, id),
    FOREIGN KEY (quiz_revision_id) REFERENCES quiz_revisions (id),
    CHECK ((grant_version = 1 AND operation = 'GRANT')
        OR (grant_version > 1 AND operation IN ('SUPERSEDE', 'REVOKE'))),
    CHECK (overlay_version > 0 AND overlay_code IN ('EXTRA_TIME_25', 'EXTRA_TIME_50', 'EXTRA_TIME_100')),
    CHECK (effective_from < expires_at),
    CHECK (reason_code IN ('APPROVED_ADJUSTMENT', 'ADMINISTRATIVE_CORRECTION', 'NO_LONGER_APPLICABLE'))
) ENGINE=InnoDB;

CREATE TRIGGER accommodation_grant_version_no_update BEFORE UPDATE ON assignment_accommodation_grant_versions
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Accommodation grant versions are immutable';
