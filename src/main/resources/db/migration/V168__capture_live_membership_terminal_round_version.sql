-- A legacy terminal receipt may have only a timestamp. New writers capture the round under the session lock.
ALTER TABLE live_memberships
    ADD COLUMN terminal_round_version BIGINT NULL,
    ADD CONSTRAINT ck_live_membership_terminal_round_version CHECK (
        terminal_round_version IS NULL OR (membership_version = 1 AND terminal_round_version >= 0)
    );
