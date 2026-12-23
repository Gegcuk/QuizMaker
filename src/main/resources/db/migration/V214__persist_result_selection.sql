-- Internal v1 projection. Automatic grades, releases and submitted forms remain authoritative.
CREATE TABLE result_selection_scope (
    id BINARY(16) NOT NULL PRIMARY KEY,
    subject_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    context_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    context_id BINARY(16) NOT NULL,
    context_version BIGINT NOT NULL,
    policy_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    form_key BINARY(32) NOT NULL,
    UNIQUE KEY uq_result_selection_scope (subject_id, revision_id, context_kind, context_id, context_version, policy_hash, form_key),
    CONSTRAINT ck_result_selection_scope CHECK (context_kind IN ('PUBLICATION','ASSIGNMENT') AND context_version > 0)
) ENGINE=InnoDB;

CREATE TABLE result_selection_entry (
    result_id BINARY(16) NOT NULL PRIMARY KEY,
    scope_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL UNIQUE,
    completed_at DATETIME(6) NOT NULL,
    duration_micros BIGINT NOT NULL,
    current_version BIGINT NOT NULL,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    basis_points INT NULL,
    KEY ix_result_selection_latest (scope_id, disposition, completed_at DESC, result_id),
    KEY ix_result_selection_best (scope_id, disposition, basis_points DESC, duration_micros, completed_at, result_id),
    CONSTRAINT fk_result_selection_entry_scope FOREIGN KEY (scope_id) REFERENCES result_selection_scope(id),
    CONSTRAINT fk_result_selection_entry_source FOREIGN KEY (result_id) REFERENCES attempt_automatic_result(id),
    CONSTRAINT ck_result_selection_entry CHECK (duration_micros >= 0 AND current_version > 0
        AND ((disposition = 'RELEASED' AND basis_points IS NOT NULL AND basis_points BETWEEN 0 AND 10000)
            OR (disposition IN ('TECHNICALLY_INVALID','INVALID') AND basis_points IS NULL)))
) ENGINE=InnoDB;

CREATE TABLE result_selection_version (
    result_id BINARY(16) NOT NULL,
    version BIGINT NOT NULL,
    event_id BINARY(16) NOT NULL UNIQUE,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    basis_points INT NULL,
    PRIMARY KEY (result_id, version),
    CONSTRAINT fk_result_selection_version_entry FOREIGN KEY (result_id) REFERENCES result_selection_entry(result_id),
    CONSTRAINT ck_result_selection_version CHECK (version > 0
        AND ((disposition = 'RELEASED' AND basis_points IS NOT NULL AND basis_points BETWEEN 0 AND 10000)
            OR (version > 1 AND disposition IN ('TECHNICALLY_INVALID','INVALID') AND basis_points IS NULL)))
) ENGINE=InnoDB;

CREATE TABLE result_selection_risk (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    scope_id BINARY(16) NOT NULL,
    consent_id BINARY(16) NOT NULL UNIQUE,
    policy_snapshot_id BINARY(16) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    accepted_at DATETIME(6) NOT NULL,
    deadline DATETIME(6) NOT NULL,
    predecessor_id BINARY(16) NOT NULL,
    predecessor_version BIGINT NOT NULL,
    consent_sequence BIGINT NOT NULL,
    cancellation_id BINARY(16) NULL UNIQUE,
    settled BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY uq_result_selection_risk_sequence (scope_id, consent_sequence),
    KEY ix_result_selection_risk_scope (scope_id, settled, consent_sequence DESC),
    CONSTRAINT fk_result_selection_risk_scope FOREIGN KEY (scope_id) REFERENCES result_selection_scope(id),
    CONSTRAINT fk_result_selection_risk_start FOREIGN KEY (attempt_id) REFERENCES attempt_lifecycle_state(attempt_id),
    CONSTRAINT fk_result_selection_risk_policy FOREIGN KEY (policy_snapshot_id) REFERENCES attempt_policy_snapshot(id),
    CONSTRAINT fk_result_selection_risk_predecessor FOREIGN KEY (predecessor_id, predecessor_version)
        REFERENCES result_selection_version(result_id, version),
    CONSTRAINT ck_result_selection_risk_time CHECK (accepted_at <= started_at AND started_at < deadline AND consent_sequence > 0
        AND (cancellation_id IS NULL OR settled))
) ENGINE=InnoDB;
