ALTER TABLE live_round_outbox_events
    ADD KEY ix_live_outbox_retention (queued_at, event_id);

CREATE TABLE live_event_retention_cursor (
    id TINYINT NOT NULL PRIMARY KEY,
    after_queued_at DATETIME(6) NULL,
    after_event_id BINARY(16) NULL,
    through_queued_at DATETIME(6) NULL,
    CHECK (id=1 AND ((after_queued_at IS NULL AND after_event_id IS NULL AND through_queued_at IS NULL)
        OR (after_queued_at IS NOT NULL AND after_event_id IS NOT NULL AND through_queued_at IS NOT NULL
            AND after_queued_at<=through_queued_at)))
) ENGINE=InnoDB;
INSERT INTO live_event_retention_cursor (id) VALUES (1);

CREATE TABLE live_event_retention_holds (
    session_id BINARY(16) NOT NULL,
    hold_id BINARY(16) NOT NULL,
    reason VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    placed_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    released_at DATETIME(6) NULL,
    PRIMARY KEY (session_id, hold_id),
    KEY ix_live_active_event_hold (session_id, released_at, ends_at),
    FOREIGN KEY (session_id) REFERENCES live_sessions(id),
    CHECK (reason IN ('LEGAL', 'SECURITY')),
    CHECK (ends_at>placed_at AND (released_at IS NULL OR released_at>=placed_at))
) ENGINE=InnoDB;

CREATE TABLE live_event_retention_hold_audit (
    session_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    hold_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    operation VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (session_id, command_id),
    FOREIGN KEY (session_id, hold_id) REFERENCES live_event_retention_holds(session_id, hold_id),
    CHECK (operation IN ('PLACE', 'RENEW', 'RELEASE')),
    CHECK (reason IN ('LEGAL', 'SECURITY'))
) ENGINE=InnoDB;

-- Grant explicitly to operators of this installation. The schema gives no role this authority.
INSERT INTO permissions (permission_name,description,resource,action)
VALUES ('LIVE_EVENT_HOLD_MANAGE','Manage holds on raw Live events','live-event','hold-manage');
