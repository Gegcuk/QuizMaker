-- Keep the original removal time even when the working database is restored.
-- The surviving command/record identities are not foreign keys to erased payloads.
CREATE TABLE live_retention_receipts (
    command_id BINARY(16) PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16) NULL,
    session_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    policy_version INT NOT NULL,
    kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_id BINARY(16) NOT NULL,
    source_version BIGINT NOT NULL,
    source_at DATETIME(6) NOT NULL,
    source_digest BINARY(32) NOT NULL,
    purpose VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    control_version BIGINT NOT NULL,
    removed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_live_retired_source (session_id, kind, target_id),
    CHECK (kind IN ('EVENT','MEMBER','ROUNDS') AND policy_version > 0 AND control_version > 0),
    CHECK ((kind='EVENT' AND purpose='RAW') OR (kind<>'EVENT' AND purpose IN ('PERSONAL','FORMAL'))),
    CHECK (source_version > 0 AND source_at <= removed_at)
) ENGINE=InnoDB;

CREATE TABLE live_restore_progress (
    session_id BINARY(16) NOT NULL,
    restore_id BINARY(16) NOT NULL,
    window_binding VARCHAR(220) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    step_number BIGINT NOT NULL,
    verified BOOLEAN NOT NULL,
    PRIMARY KEY (session_id, restore_id),
    CHECK (step_number >= 0 AND verified IN (0,1))
) ENGINE=InnoDB;

ALTER TABLE live_round_outbox_events ADD KEY ix_live_event_scope (session_id,event_id);
