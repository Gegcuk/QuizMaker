ALTER TABLE live_round_outbox_events
    ADD COLUMN transport_accepted_at DATETIME(6) NULL;
