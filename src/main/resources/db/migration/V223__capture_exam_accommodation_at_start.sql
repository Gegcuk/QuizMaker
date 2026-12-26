ALTER TABLE attempt_policy_snapshot
    DROP CHECK chk_policy_snapshot_version,
    ADD CONSTRAINT chk_policy_snapshot_version CHECK (
        schema_version = 1 AND resolver_version = 1 AND (
            canonical_version = 1 OR (canonical_version = 2
                AND JSON_VALUE(canonical_json, '$.canonicalVersion' RETURNING UNSIGNED) = 2
                AND CAST(JSON_VALUE(canonical_json, '$.preset.id') AS BINARY) = CAST('FORMAL_EXAM' AS BINARY)
                AND JSON_VALUE(canonical_json, '$.preset.version' RETURNING UNSIGNED) = 1) IS TRUE
        )
    );

-- Grant references can be erased by the accommodation retention owner independently of timing.
CREATE TABLE attempt_accommodation_grant (
    attempt_id BINARY(16) NOT NULL,
    assignment_id BINARY(16) NOT NULL,
    grant_id BINARY(16) NOT NULL,
    grant_version BIGINT NOT NULL,
    overlay_version SMALLINT NOT NULL,
    overlay_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (attempt_id, grant_id),
    KEY ix_attempt_accommodation_assignment (assignment_id, grant_id, grant_version),
    FOREIGN KEY (attempt_id) REFERENCES attempt_lifecycle_state(attempt_id) ON DELETE CASCADE,
    CHECK (grant_version > 0 AND overlay_version > 0),
    CHECK (REGEXP_LIKE(overlay_hash, '^[0-9a-f]{64}$', 'c'))
) ENGINE=InnoDB;
