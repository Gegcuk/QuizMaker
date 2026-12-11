-- #835: current assignment administration and replay evidence. Existing roles receive no grants.
INSERT IGNORE INTO permissions(permission_name,description,resource,action) VALUES
    ('ASSIGNMENT_DELEGATE','Delegate eligible assignment management rights','assignment','delegate'),
    ('ASSIGNMENT_TRANSFER','Transfer assignment management','assignment','transfer');

CREATE TABLE assignment_management_grants (
    assignment_id BINARY(16) NOT NULL,
    grant_id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    permission VARCHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    granted_by BINARY(16) NOT NULL,
    granted_version BIGINT NOT NULL,
    revoked_version BIGINT NULL,
    active_user BINARY(16) GENERATED ALWAYS AS (IF(revoked_version IS NULL, user_id, NULL)) STORED,
    PRIMARY KEY (assignment_id, grant_id),
    UNIQUE KEY uq_assignment_active_grant (assignment_id, active_user, permission, source),
    KEY ix_assignment_current_grants (assignment_id, revoked_version, grant_id),
    FOREIGN KEY (assignment_id) REFERENCES assignment_publication_heads(assignment_id),
    CHECK (permission IN ('ASSIGNMENT_CREATE','ASSIGNMENT_PUBLISH')),
    CHECK (source IN ('DELEGATED','RETAINED')),
    CHECK (granted_version > 0 AND (revoked_version IS NULL OR revoked_version > granted_version))
);

CREATE TABLE assignment_management_receipts (
    assignment_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    operation VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BINARY(16) NOT NULL,
    result_version BIGINT NOT NULL,
    previous_owner_id BINARY(16) NULL,
    retain_draft BOOLEAN NOT NULL,
    retain_publish BOOLEAN NOT NULL,
    grant_id BINARY(16) NULL,
    audit_id BINARY(16) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (assignment_id, actor_id, command_id),
    KEY ix_assignment_previous_owner (assignment_id, previous_owner_id, result_version),
    UNIQUE KEY uq_assignment_management_audit (audit_id),
    FOREIGN KEY (assignment_id) REFERENCES assignment_publication_heads(assignment_id),
    FOREIGN KEY (assignment_id, grant_id) REFERENCES assignment_management_grants(assignment_id, grant_id),
    CHECK (result_version > 0),
    CHECK ((operation = 'TRANSFER' AND previous_owner_id IS NOT NULL AND grant_id IS NULL)
        OR (operation IN ('DELEGATE','REVOKE') AND previous_owner_id IS NULL AND grant_id IS NOT NULL
            AND retain_draft = FALSE AND retain_publish = FALSE))
);

CREATE TRIGGER assignment_management_receipt_no_update BEFORE UPDATE ON assignment_management_receipts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment management receipt is immutable';
