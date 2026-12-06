-- Live owns prospective session state. Mutable user/quiz rows do not cascade into this history.
CREATE TABLE live_sessions (
    id BINARY(16) NOT NULL PRIMARY KEY,
    host_id BINARY(16) NOT NULL,
    quiz_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    create_command_id BINARY(16) NOT NULL,
    start_command_id BINARY(16) NULL,
    mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    config_version SMALLINT NOT NULL,
    capacity SMALLINT NOT NULL,
    round_seconds SMALLINT NOT NULL,
    state_version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    started_at DATETIME(6) NULL,
    UNIQUE KEY uq_live_host_create (host_id, create_command_id),
    CONSTRAINT fk_live_session_publication FOREIGN KEY (quiz_id, revision_id)
        REFERENCES quiz_publications(quiz_id, revision_id),
    CONSTRAINT ck_live_session_config CHECK (
        mode='INDIVIDUAL' AND config_version=1 AND capacity BETWEEN 2 AND 500
        AND round_seconds BETWEEN 5 AND 300
    ),
    CONSTRAINT ck_live_session_start CHECK (
        (state_version=0 AND start_command_id IS NULL AND started_at IS NULL) OR
        (state_version=1 AND start_command_id IS NOT NULL AND started_at IS NOT NULL)
    )
) ENGINE=InnoDB;
