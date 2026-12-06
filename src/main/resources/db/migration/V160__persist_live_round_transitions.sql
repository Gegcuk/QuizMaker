ALTER TABLE live_sessions ADD UNIQUE KEY uq_live_session_revision (id, revision_id);

-- One append is the new state, command receipt, and durable transition event.
CREATE TABLE live_round_transitions (
    session_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    state_version BIGINT NOT NULL,
    event_version SMALLINT NOT NULL DEFAULT 1,
    command_id BINARY(16) NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BINARY(16) NULL,
    audit_reason VARCHAR(500) NULL,
    phase VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    round_number INT NOT NULL,
    item_id BINARY(16) NOT NULL,
    item_position INT NOT NULL,
    opened_at DATETIME(6) NOT NULL,
    deadline DATETIME(6) NOT NULL,
    closed_at DATETIME(6) NULL,
    PRIMARY KEY (session_id, state_version),
    UNIQUE KEY uq_live_round_command (session_id, command_id),
    CONSTRAINT fk_live_round_session FOREIGN KEY (session_id, revision_id)
        REFERENCES live_sessions(id, revision_id),
    CONSTRAINT fk_live_round_item FOREIGN KEY (revision_id, item_id)
        REFERENCES quiz_revision_items(quiz_revision_id, id),
    CONSTRAINT ck_live_round_version CHECK (
        event_version=1 AND state_version>=2 AND round_number>=1 AND item_position>=0
    ),
    CONSTRAINT ck_live_round_window CHECK (
        deadline > opened_at
        AND ((operation='OPEN_NEXT' AND phase='OPEN' AND closed_at IS NULL)
          OR (operation IN ('HOST_CLOSE_DUE','EXPIRE','FORCE_CLOSE') AND phase IN ('CLOSED','FINISHED')
              AND closed_at IS NOT NULL AND closed_at BETWEEN opened_at AND deadline))
        AND (operation NOT IN ('HOST_CLOSE_DUE','EXPIRE') OR closed_at=deadline)
    ),
    CONSTRAINT ck_live_round_authority CHECK (
        ((operation='EXPIRE' AND actor_id IS NULL) OR (operation<>'EXPIRE' AND actor_id IS NOT NULL))
        AND ((operation='FORCE_CLOSE' AND audit_reason IS NOT NULL AND CHAR_LENGTH(audit_reason)>0)
          OR (operation<>'FORCE_CLOSE' AND audit_reason IS NULL))
    )
) ENGINE=InnoDB;
