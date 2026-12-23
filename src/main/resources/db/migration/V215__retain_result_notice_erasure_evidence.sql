-- Scoped notification retirement and authenticated restore checkpoints. No legacy inference.
ALTER TABLE result_notice_mail ADD INDEX ix_result_notice_mail_retention_scan (recipient_id,id);

CREATE TABLE result_notice_erasure (
    command_id BINARY(16) PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16) NULL,
    recipient_id BINARY(16) NOT NULL,
    target_kind VARCHAR(16) NOT NULL,
    target_id BINARY(16) NOT NULL,
    target_reference BINARY(16) NOT NULL,
    target_version BIGINT NOT NULL,
    target_at DATETIME(6) NULL,
    erased_at DATETIME(6) NOT NULL,
    KEY ix_result_notice_erasure_scope (installation_id,recipient_id,erased_at,command_id),
    CHECK (target_version > 0)
) ENGINE=InnoDB;

-- Minimal suppression facts outlive disposable notice detail and survive absent snapshot rows.
CREATE TABLE result_notice_suppression (
    target_kind VARCHAR(16) NOT NULL,
    target_id BINARY(16) NOT NULL,
    recipient_id BINARY(16) NOT NULL,
    erased_at DATETIME(6) NOT NULL,
    PRIMARY KEY (target_kind,target_id),
    CHECK (target_kind IN ('NOTICE','RECIPIENT'))
) ENGINE=InnoDB;

CREATE TABLE result_notice_restore_checkpoint (
    restore_id BINARY(16) PRIMARY KEY,
    window_binding VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    applied_position BIGINT NOT NULL,
    CHECK (applied_position >= 0)
) ENGINE=InnoDB;

CREATE TABLE result_notice_retention_scope (
    recipient_id BINARY(16) PRIMARY KEY
) ENGINE=InnoDB;
