-- One lock per account, shared across installations and organizations.
CREATE TABLE recording_admission_owners (
    owner_id BINARY(16) PRIMARY KEY
);

-- UTC epoch seconds with nanoseconds. No paths, names, raw payloads or provider data.
CREATE TABLE recording_sources (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    recording_id BINARY(16) NOT NULL UNIQUE,
    revision_id BINARY(16) NOT NULL UNIQUE,
    owner_id BINARY(16) NOT NULL,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16),
    command_id BINARY(16),
    uploaded_at DECIMAL(21,9),
    expires_at DECIMAL(21,9) GENERATED ALWAYS AS (uploaded_at + 86400) STORED,
    byte_count BIGINT,
    submission_digest BINARY(32),
    stage_version BIGINT NOT NULL DEFAULT 0,
    phase ENUM('WRITING','ABORTED','PENDING','RUNNING','UNKNOWN','FAILED','INVALID','CANCELLED','DELIVERED') NOT NULL,
    recovery_required BOOLEAN NOT NULL DEFAULT FALSE,
    transcript_id BINARY(16),
    disposal ENUM('KEEP','DELETE','GONE') NOT NULL DEFAULT 'KEEP',
    due_at DECIMAL(21,9) GENERATED ALWAYS AS (
        CASE WHEN disposal='GONE' THEN NULL
             WHEN disposal='DELETE' OR phase='WRITING' THEN 0
             WHEN phase IN ('PENDING','FAILED') AND NOT recovery_required THEN expires_at
        END
    ) STORED,
    CONSTRAINT fk_recording_owner FOREIGN KEY (owner_id) REFERENCES recording_admission_owners(owner_id),
    CONSTRAINT uq_recording_command UNIQUE (owner_id, command_id),
    CONSTRAINT chk_recording_submission CHECK (
        (phase IN ('WRITING','ABORTED') AND uploaded_at IS NULL AND byte_count IS NULL AND submission_digest IS NULL)
        OR (phase NOT IN ('WRITING','ABORTED') AND uploaded_at IS NOT NULL AND byte_count IS NOT NULL
            AND byte_count BETWEEN 1 AND 250000000 AND submission_digest IS NOT NULL)
    ),
    CONSTRAINT chk_recording_lifecycle CHECK (
        stage_version >= 0 AND (phase='ABORTED') = (command_id IS NULL)
        AND (phase='DELIVERED') = (transcript_id IS NOT NULL)
        AND (disposal='KEEP' OR (NOT recovery_required AND phase NOT IN ('WRITING','RUNNING','UNKNOWN')))
    ),
    INDEX ix_recording_occupancy (owner_id, phase, expires_at),
    INDEX ix_recording_cleanup (due_at, seq)
);
