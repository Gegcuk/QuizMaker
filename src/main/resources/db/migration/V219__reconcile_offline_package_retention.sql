-- Security evidence has its own lifetime. Removing a package does not cascade into this journal.
CREATE TABLE attempt_offline_security_event (
    event_id BINARY(16) PRIMARY KEY,
    package_id BINARY(16) NOT NULL,
    manifest_version INT NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    KEY ix_offline_security_package (package_id, event_id)
) ENGINE=InnoDB;

-- These committed removal facts must be archived independently of the database being restored.
CREATE TABLE attempt_offline_removal (
    operation_id BINARY(16) NOT NULL,
    installation_id BINARY(16) NULL,
    attempt_id BINARY(16) NOT NULL,
    subject_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    package_id BINARY(16) NOT NULL,
    manifest_version INT NOT NULL,
    policy_version INT NOT NULL,
    action VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id BINARY(16) NULL,
    source_at DATETIME(6) NOT NULL,
    removed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (attempt_id, operation_id),
    KEY ix_offline_removal_binding (attempt_id, subject_id, package_id, action)
) ENGINE=InnoDB;

CREATE TABLE attempt_offline_restore_checkpoint (
    restore_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    window_binding VARCHAR(320) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    position BIGINT NOT NULL,
    PRIMARY KEY (restore_id, attempt_id),
    CONSTRAINT ck_offline_restore_position CHECK (position >= 0)
) ENGINE=InnoDB;
