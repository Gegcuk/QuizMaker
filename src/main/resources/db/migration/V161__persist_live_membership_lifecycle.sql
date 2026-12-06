-- Keep the admission receipt intact. The first terminal command owns the lifecycle receipt.
ALTER TABLE live_memberships
    ADD COLUMN membership_version TINYINT UNSIGNED NOT NULL DEFAULT 0,
    ADD COLUMN terminal_kind VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN terminal_command_id BINARY(16) NULL,
    ADD COLUMN terminal_actor_id BINARY(16) NULL,
    ADD COLUMN terminal_at DATETIME(6) NULL,
    ADD CONSTRAINT ck_live_membership_lifecycle CHECK (
        (membership_version = 0 AND terminal_kind IS NULL AND terminal_command_id IS NULL
            AND terminal_actor_id IS NULL AND terminal_at IS NULL)
        OR
        (membership_version = 1 AND terminal_kind IS NOT NULL AND terminal_command_id IS NOT NULL
            AND terminal_actor_id IS NOT NULL AND terminal_at IS NOT NULL AND terminal_at >= admitted_at
            AND ((terminal_kind = 'LEFT' AND terminal_actor_id = participant_id) OR terminal_kind = 'REMOVED'))
    );
