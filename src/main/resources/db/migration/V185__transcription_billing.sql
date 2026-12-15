-- Keep existing ordinals. Deploy readers before enabling the first transcription writer.
ALTER TABLE token_transactions
    MODIFY source ENUM('QUIZ_GENERATION','AI_CHECK','ADMIN','STRIPE','TRANSCRIPTION') NOT NULL,
    ALGORITHM=INPLACE, LOCK=NONE;

-- A confirmed recording stays funded until the stage owner resolves its outcome.
-- The quiz reservation sweeper must never expire an unresolved recording.
CREATE TABLE transcription_reservations (
    reservation_id BINARY(16) PRIMARY KEY,
    user_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    offer_id BINARY(16) NOT NULL,
    amount_tokens BIGINT NOT NULL,
    confirmation_v1 VARBINARY(2048) NOT NULL,
    outcome ENUM('DELIVERED','CANCELLED','DEFINITIVE_FAILURE') NULL,
    outcome_version BIGINT NULL,
    transcript_id BINARY(16) NULL,
    CONSTRAINT fk_transcription_balance FOREIGN KEY (user_id) REFERENCES balances(user_id),
    CONSTRAINT uq_transcription_command UNIQUE (user_id, command_id),
    CONSTRAINT uq_transcription_offer UNIQUE (user_id, offer_id),
    CONSTRAINT chk_transcription_amount CHECK (amount_tokens > 0),
    CONSTRAINT chk_transcription_outcome CHECK (
        (outcome IS NULL AND outcome_version IS NULL AND transcript_id IS NULL)
        OR (outcome IS NOT NULL AND outcome_version IS NOT NULL AND outcome_version >= 0
            AND ((outcome = 'DELIVERED') = (transcript_id IS NOT NULL)))
    )
) ENGINE=InnoDB;
