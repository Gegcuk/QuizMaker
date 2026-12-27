-- One committed removal per grant chain. Archive independently before accepting restore coverage.
-- No FK to the retired versions or attempts. Their evidence has separate lifetimes.
CREATE TABLE accommodation_retirement (
    operation_id BINARY(16) PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16) NULL,
    assignment_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    grant_id BINARY(16) NOT NULL,
    grant_version BIGINT NOT NULL,
    head_version BIGINT NOT NULL,
    protection_version BIGINT NOT NULL,
    close_at DATETIME(6) NOT NULL,
    link_count BIGINT NOT NULL,
    link_digest BINARY(32) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    policy_version INT NOT NULL,
    removed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_accommodation_retired_grant (assignment_id, grant_id),
    KEY ix_accommodation_retired_scope (installation_id, assignment_id, removed_at, operation_id),
    CHECK (grant_version > 0 AND head_version > 0 AND protection_version > 0 AND link_count >= 0),
    CHECK (policy_version > 0 AND removed_at >= DATE_ADD(close_at, INTERVAL 90 DAY))
) ENGINE=InnoDB;

CREATE TABLE accommodation_restore_checkpoint (
    restore_id BINARY(16) NOT NULL,
    assignment_id BINARY(16) NOT NULL,
    window_binding VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    applied_count BIGINT NOT NULL,
    verified BOOLEAN NOT NULL,
    PRIMARY KEY (restore_id, assignment_id),
    CHECK (applied_count >= 0 AND verified IN (0,1))
) ENGINE=InnoDB;
