ALTER TABLE live_sessions
    ADD COLUMN team_count SMALLINT NULL,
    DROP CHECK ck_live_session_config,
    ADD CONSTRAINT ck_live_session_mode_config CHECK (
        config_version=1 AND capacity BETWEEN 2 AND 500 AND round_seconds BETWEEN 5 AND 300 AND (
            (mode='INDIVIDUAL' AND team_count IS NULL) OR
            (mode='TEAM' AND team_count IS NOT NULL AND team_count BETWEEN 2 AND capacity)
        )
    );

CREATE TABLE live_team_rosters (
    session_id BINARY(16) NOT NULL PRIMARY KEY,
    version BIGINT NOT NULL,
    is_locked BOOLEAN NOT NULL,
    CONSTRAINT fk_live_team_roster_session FOREIGN KEY (session_id) REFERENCES live_sessions(id),
    CONSTRAINT ck_live_team_roster_state CHECK (version > 0 AND is_locked IN (0, 1))
) ENGINE=InnoDB;

CREATE TABLE live_team_assignments (
    session_id BINARY(16) NOT NULL,
    membership_id BINARY(16) NOT NULL,
    team_number SMALLINT NOT NULL,
    PRIMARY KEY (session_id, membership_id),
    CONSTRAINT fk_live_team_assignment_roster FOREIGN KEY (session_id) REFERENCES live_team_rosters(session_id),
    CONSTRAINT fk_live_team_assignment_member FOREIGN KEY (session_id, membership_id)
        REFERENCES live_memberships(session_id, id),
    CONSTRAINT ck_live_team_assignment_number CHECK (team_number BETWEEN 1 AND 500)
) ENGINE=InnoDB;

CREATE TABLE live_team_receipts (
    session_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expected_version BIGINT NOT NULL,
    membership_id BINARY(16) NULL,
    team_number SMALLINT NULL,
    allocation JSON NULL,
    PRIMARY KEY (session_id, command_id),
    UNIQUE KEY uq_live_team_receipt_version (session_id, expected_version),
    CONSTRAINT fk_live_team_receipt_roster FOREIGN KEY (session_id) REFERENCES live_team_rosters(session_id),
    CONSTRAINT ck_live_team_receipt_shape CHECK (expected_version >= 0 AND (
        (operation='ASSIGN' AND membership_id IS NOT NULL AND team_number IS NOT NULL
            AND team_number BETWEEN 1 AND 500 AND allocation IS NULL) OR
        (operation='ALLOCATE' AND membership_id IS NULL AND team_number IS NULL AND allocation IS NOT NULL
            AND JSON_TYPE(allocation)='OBJECT' AND JSON_LENGTH(allocation) BETWEEN 2 AND 500) OR
        (operation='LOCK' AND membership_id IS NULL AND team_number IS NULL AND allocation IS NULL)
    ))
) ENGINE=InnoDB;
