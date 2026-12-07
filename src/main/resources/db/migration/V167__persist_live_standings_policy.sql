ALTER TABLE live_sessions
    ADD COLUMN standings_policy VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CONTINUOUS',
    ADD CONSTRAINT ck_live_standings_policy CHECK (
        standings_policy IN ('CONTINUOUS','END_OF_ROUND','END_OF_SESSION','HOST_RELEASE','NEVER')
    );

CREATE TABLE live_standings_score_revisions (
    response_id BINARY(16) NOT NULL,
    source_version BIGINT NOT NULL,
    earned_points TINYINT UNSIGNED NULL,
    PRIMARY KEY (response_id, source_version),
    CONSTRAINT fk_live_standings_score_revision FOREIGN KEY (response_id) REFERENCES live_round_scores(response_id),
    CONSTRAINT ck_live_standings_score_revision CHECK (source_version > 0 AND earned_points IN (0,1))
) ENGINE=InnoDB;

CREATE TABLE live_standings_publications (
    session_id BINARY(16) NOT NULL,
    publication_version BIGINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    format_version SMALLINT NOT NULL DEFAULT 1,
    preview_version CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    snapshot JSON NOT NULL,
    PRIMARY KEY (session_id, publication_version),
    UNIQUE KEY uq_live_standings_publication_command (session_id, command_id),
    CONSTRAINT fk_live_standings_publication_session FOREIGN KEY (session_id) REFERENCES live_sessions(id),
    CONSTRAINT ck_live_standings_publication CHECK (publication_version > 0 AND format_version > 0 AND JSON_TYPE(snapshot) = 'ARRAY' AND JSON_LENGTH(snapshot) <= 500)
) ENGINE=InnoDB;
