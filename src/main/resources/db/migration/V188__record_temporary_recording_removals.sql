-- V186 owns the exact recording/revision and its immutable scope. Never infer a
-- receipt for an older GONE row. The independent journal survives a DB restore.
CREATE TABLE recording_removals (
    revision_id BINARY(16) PRIMARY KEY,
    stage_version BIGINT NOT NULL,
    purpose_version INT NOT NULL,
    protection_version BIGINT NOT NULL,
    started_at DECIMAL(21,9) NOT NULL,
    erased_at DECIMAL(21,9),
    audit_id BINARY(16) NOT NULL UNIQUE,
    CONSTRAINT fk_removed_source FOREIGN KEY (revision_id) REFERENCES recording_sources(revision_id),
    CONSTRAINT chk_recording_removal CHECK (stage_version >= 0 AND purpose_version > 0 AND protection_version >= 0
        AND (erased_at IS NULL OR erased_at >= started_at))
);

-- One new restore ID per fenced import, independent of any restored checkpoint.
CREATE TABLE recording_replay (
    restore_id BINARY(16) PRIMARY KEY,
    binding CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    applied_through BIGINT NOT NULL,
    next_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    CONSTRAINT chk_recording_progress CHECK (applied_through >= 0)
);
