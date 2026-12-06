CREATE TABLE live_join_grants (
    id BINARY(16) NOT NULL PRIMARY KEY,
    session_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    credential_digest BINARY(32) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    UNIQUE KEY uq_live_join_grant_digest (credential_digest),
    UNIQUE KEY uq_live_join_grant_scope (session_id, participant_id, id),
    CONSTRAINT fk_live_join_grant_session FOREIGN KEY (session_id) REFERENCES live_sessions(id)
) ENGINE=InnoDB;

-- A membership row is also the immutable receipt for the command that created it.
CREATE TABLE live_memberships (
    id BINARY(16) NOT NULL PRIMARY KEY,
    session_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    grant_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    admitted_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_live_membership_participant (session_id, participant_id),
    CONSTRAINT fk_live_membership_grant FOREIGN KEY (session_id, participant_id, grant_id)
        REFERENCES live_join_grants(session_id, participant_id, id)
) ENGINE=InnoDB;
