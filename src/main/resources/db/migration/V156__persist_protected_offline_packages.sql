-- Keep the one-issuance invariant after the detailed issuance evidence has expired.
CREATE TABLE attempt_offline_package_used (
    attempt_id BINARY(16) PRIMARY KEY,
    CONSTRAINT fk_offline_use_attempt FOREIGN KEY (attempt_id)
        REFERENCES attempt_lifecycle_state(attempt_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE attempt_offline_package (
    attempt_id BINARY(16) PRIMARY KEY,
    package_id BINARY(16) NOT NULL UNIQUE,
    command_id BINARY(16) NOT NULL,
    subject_id BINARY(16) NOT NULL,
    form_id BINARY(16) NOT NULL,
    manifest_version INT NOT NULL,
    form_schema_version INT NOT NULL,
    algorithm_version INT NOT NULL,
    key_version INT NOT NULL,
    issued_state_version BIGINT NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    protected_payload LONGBLOB NULL,
    payload_available BOOLEAN GENERATED ALWAYS AS (protected_payload IS NOT NULL) STORED,
    INDEX ix_offline_payload_expiry (payload_available, expires_at, attempt_id),
    INDEX ix_offline_metadata_expiry (expires_at, attempt_id),
    CONSTRAINT fk_offline_package_use FOREIGN KEY (attempt_id)
        REFERENCES attempt_offline_package_used(attempt_id) ON DELETE CASCADE,
    CONSTRAINT ck_offline_package_versions CHECK (manifest_version > 0 AND form_schema_version > 0
        AND algorithm_version > 0 AND key_version > 0 AND issued_state_version >= 0),
    CONSTRAINT ck_offline_package_time CHECK (expires_at > issued_at
        AND expires_at <= DATE_ADD(issued_at, INTERVAL 7 DAY)),
    CONSTRAINT ck_offline_package_revocation CHECK (revoked_at IS NULL OR protected_payload IS NULL)
) ENGINE=InnoDB;
