ALTER TABLE live_round_outbox_streams
    ADD KEY ix_live_round_outbox_quarantine (dead_lettered_at);
