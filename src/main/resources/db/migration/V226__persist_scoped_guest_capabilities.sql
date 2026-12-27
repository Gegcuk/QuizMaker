CREATE TABLE guest_entry_capabilities (
    id BINARY(16) PRIMARY KEY,
    fingerprint BINARY(32) NOT NULL UNIQUE,
    schema_version SMALLINT NOT NULL,
    family ENUM('PRACTICE','EXAM') NOT NULL,
    resource_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    legacy_link_id BINARY(16) UNIQUE,
    mode ENUM('PRACTICE_SHARED','PRACTICE_ONE_TIME','EXAM_SHARED','EXAM_PERSONAL') NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6),
    exchanged_at DATETIME(6),
    INDEX ix_guest_entry_expiry (expires_at, id),
    CHECK (schema_version = 1 AND issued_at < expires_at),
    CHECK ((family = 'PRACTICE') = (mode IN ('PRACTICE_SHARED','PRACTICE_ONE_TIME'))),
    CHECK (legacy_link_id IS NULL OR family = 'PRACTICE'),
    CHECK (exchanged_at IS NULL OR mode IN ('PRACTICE_ONE_TIME','EXAM_PERSONAL'))
) ENGINE=InnoDB;

-- Keep the entry identity and exact target here so that independent access does not
-- require a live entry row. Retention and restore reconciliation belong to #1049.
CREATE TABLE guest_access_capabilities (
    id BINARY(16) PRIMARY KEY,
    fingerprint BINARY(32) NOT NULL UNIQUE,
    schema_version SMALLINT NOT NULL,
    entry_id BINARY(16) NOT NULL,
    root_id BINARY(16) NOT NULL,
    subject_id BINARY(16) NOT NULL,
    family ENUM('PRACTICE','EXAM') NOT NULL,
    resource_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    scope ENUM('START','EXECUTE','RESULT','REVIEW') NOT NULL,
    target_id BINARY(16) NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6),
    first_used_at DATETIME(6),
    withdrawn_at DATETIME(6),
    exchange_id BINARY(16),
    predecessor_id BINARY(16),
    UNIQUE KEY uq_guest_access_exchange (entry_id, exchange_id),
    UNIQUE KEY uq_guest_access_predecessor (predecessor_id),
    INDEX ix_guest_access_expiry (expires_at, id),
    CHECK (schema_version = 1 AND issued_at < expires_at),
    CHECK (scope <> 'START' OR (target_id = resource_id AND
           (exchange_id IS NOT NULL OR predecessor_id IS NOT NULL))),
    CHECK (exchange_id IS NULL OR (scope = 'START' AND predecessor_id IS NULL)),
    CHECK ((root_id = id) = (predecessor_id IS NULL)),
    CHECK (withdrawn_at IS NULL OR root_id = id)
) ENGINE=InnoDB;
