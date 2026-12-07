CREATE TABLE live_round_outbox_events (
    session_id BINARY(16) NOT NULL,
    round_version BIGINT NOT NULL,
    event_id BINARY(16) NOT NULL,
    format_version SMALLINT NOT NULL,
    queued_at DATETIME(6) NOT NULL,
    PRIMARY KEY (session_id, round_version),
    UNIQUE KEY uq_live_round_outbox_event (event_id),
    CONSTRAINT fk_live_round_outbox_transition FOREIGN KEY (session_id, round_version)
        REFERENCES live_round_transitions(session_id, state_version),
    CONSTRAINT ck_live_round_outbox_format CHECK (format_version > 0)
) ENGINE=InnoDB;

-- One indexed dispatch position per stream, even when many events wait behind its head.
CREATE TABLE live_round_outbox_streams (
    session_id BINARY(16) NOT NULL PRIMARY KEY,
    last_delivered_version BIGINT NULL,
    head_version BIGINT NULL,
    head_queued_at DATETIME(6) NULL,
    ready_at DATETIME(6) NULL,
    claim_token BINARY(16) NULL,
    attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
    dead_letter_reason VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dead_lettered_at DATETIME(6) NULL,
    KEY ix_live_round_outbox_ready (ready_at, session_id),
    KEY ix_live_round_outbox_backlog (head_queued_at),
    CONSTRAINT fk_live_round_outbox_stream_session FOREIGN KEY (session_id) REFERENCES live_sessions(id),
    CONSTRAINT ck_live_round_outbox_head CHECK (
        ((head_version IS NULL AND head_queued_at IS NULL AND ready_at IS NULL AND attempts = 0)
          OR (head_version IS NOT NULL AND head_queued_at IS NOT NULL
              AND (ready_at IS NOT NULL OR dead_letter_reason IS NOT NULL)))
        AND (last_delivered_version IS NULL OR head_version IS NULL OR last_delivered_version < head_version)
        AND (claim_token IS NULL OR (attempts > 0 AND ready_at IS NOT NULL))
        AND ((dead_letter_reason IS NULL AND dead_lettered_at IS NULL)
          OR (dead_letter_reason IS NOT NULL AND dead_lettered_at IS NOT NULL
              AND ready_at IS NULL AND head_version IS NOT NULL))
    )
) ENGINE=InnoDB;
