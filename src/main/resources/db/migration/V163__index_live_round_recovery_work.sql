-- A missing recovery version marks started sessions that predate this index.
-- Transition history remains authoritative. Recovery rebuilds older entries in bounded batches.
ALTER TABLE live_sessions
    ADD recovery_round_version BIGINT NULL,
    ADD recovery_deadline DATETIME(6) NULL,
    ADD recovery_command_id BINARY(16) NULL,
    ADD KEY ix_live_recovery_due (recovery_deadline, id),
    ADD KEY ix_live_recovery_missing (recovery_round_version, state_version, id),
    ADD CONSTRAINT ck_live_recovery_work CHECK (
        (recovery_round_version IS NULL OR recovery_round_version >= 1)
        AND ((recovery_deadline IS NULL AND recovery_command_id IS NULL)
          OR (recovery_deadline IS NOT NULL AND recovery_command_id IS NOT NULL
              AND recovery_round_version IS NOT NULL AND recovery_round_version >= 2))
    );
