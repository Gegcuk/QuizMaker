-- A retired attempt still occupies its unique subject slot. No historical user or
-- legacy sentinel is converted, and no remaining guest can claim the slot again.
ALTER TABLE attempt_participant_subject
    DROP CHECK chk_attempt_subject_identity,
    ADD CONSTRAINT chk_attempt_subject_identity CHECK (
        (((CAST(subject_type AS BINARY) = CAST('AUTHENTICATED_USER' AS BINARY) AND user_id IS NOT NULL)
            OR (CAST(subject_type AS BINARY) = CAST('RETIRED_GUEST' AS BINARY) AND user_id IS NULL))
            AND guest_subject_id IS NULL AND guest_entry_id IS NULL AND guest_resource_family IS NULL
            AND guest_resource_id IS NULL AND guest_publication_id IS NULL AND guest_admission_expires_at IS NULL)
        OR
        (CAST(subject_type AS BINARY) = CAST('CAPABILITY_GUEST' AS BINARY) AND user_id IS NULL
            AND guest_subject_id IS NOT NULL AND guest_entry_id IS NOT NULL
            AND guest_resource_family IS NOT NULL
            AND CAST(guest_resource_family AS BINARY) IN (CAST('PRACTICE' AS BINARY), CAST('EXAM' AS BINARY))
            AND guest_resource_id IS NOT NULL AND guest_publication_id IS NOT NULL AND guest_admission_expires_at IS NOT NULL)
    ),
    ADD INDEX ix_guest_binding_page (guest_resource_family, guest_resource_id, guest_publication_id, attempt_id);

ALTER TABLE guest_entry_capabilities
    ADD INDEX ix_guest_entry_page (family, resource_id, publication_id, id);
ALTER TABLE guest_access_capabilities
    ADD INDEX ix_guest_access_page (family, resource_id, publication_id, id),
    ADD INDEX ix_guest_independent_access (entry_id, subject_id, expires_at);

-- Denial only. Do not make an expired credential or legacy mapping reusable
-- by deleting its former unique key. No participant or target data.
CREATE TABLE guest_retired_key (
    deny_key BINARY(32) PRIMARY KEY
) ENGINE=InnoDB;

-- No cascade to this independent A30 purpose. Only source operations with a
-- committed timestamp are imported. The rate-limit buckets are not audit events.
CREATE TABLE guest_security_event (
    id BINARY(16) PRIMARY KEY,
    schema_version SMALLINT NOT NULL,
    family VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    source_id BINARY(16) NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_guest_security_source (source_id, kind),
    KEY ix_guest_security_page (family, resource_id, publication_id, id)
) ENGINE=InnoDB;

INSERT INTO guest_security_event
SELECT UUID_TO_BIN(UUID()), schema_version, family, resource_id, publication_id, id, events.kind,
    CASE events.kind WHEN 'INVITED' THEN issued_at WHEN 'CONSUMED' THEN exchanged_at ELSE revoked_at END
FROM guest_entry_capabilities
CROSS JOIN (SELECT 'INVITED' kind UNION ALL SELECT 'CONSUMED' UNION ALL SELECT 'CLOSED') events
WHERE events.kind='INVITED' OR (events.kind='CONSUMED' AND exchanged_at IS NOT NULL)
    OR (events.kind='CLOSED' AND revoked_at IS NOT NULL);

INSERT INTO guest_security_event
SELECT UUID_TO_BIN(UUID()), schema_version, family, resource_id, publication_id, id,
    IF(events.kind='ISSUED' AND exchange_id IS NOT NULL, 'EXCHANGED', events.kind),
    CASE events.kind WHEN 'ISSUED' THEN issued_at WHEN 'FIRST_USE' THEN first_used_at
        WHEN 'ROTATED' THEN revoked_at ELSE withdrawn_at END
FROM guest_access_capabilities
CROSS JOIN (SELECT 'ISSUED' kind UNION ALL SELECT 'FIRST_USE' UNION ALL SELECT 'ROTATED' UNION ALL SELECT 'WITHDRAWN') events
WHERE events.kind='ISSUED' OR (events.kind='FIRST_USE' AND first_used_at IS NOT NULL AND root_id=id)
    OR (events.kind='ROTATED' AND revoked_at IS NOT NULL) OR (events.kind='WITHDRAWN' AND withdrawn_at IS NOT NULL);

CREATE TABLE guest_retention_receipt (
    command_id BINARY(16) PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16),
    family VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    policy_version INT NOT NULL,
    kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_id BINARY(16) NOT NULL,
    source_version SMALLINT NOT NULL,
    source_at DATETIME(6) NOT NULL,
    source_digest BINARY(32) NOT NULL,
    protection_version BIGINT NOT NULL,
    removed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_guest_removal (kind, target_id)
) ENGINE=InnoDB;

CREATE TABLE guest_restore_checkpoint (
    restore_id BINARY(16) NOT NULL,
    family VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resource_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    window_binding VARCHAR(300) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    position BIGINT NOT NULL,
    verified BOOLEAN NOT NULL,
    PRIMARY KEY (restore_id, family, resource_id, publication_id),
    CHECK (position >= 0)
) ENGINE=InnoDB;
