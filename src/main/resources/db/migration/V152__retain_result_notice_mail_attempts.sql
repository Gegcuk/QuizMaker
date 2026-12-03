-- Handoff serialization is scoped to one recipient and one preference, independent of notice processing.
CREATE TABLE result_notice_mail_handoff (
    recipient_id BINARY(16) NOT NULL,
    channel VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (recipient_id,channel),
    FOREIGN KEY (recipient_id) REFERENCES users(user_id)
) ENGINE=InnoDB;

-- Distinguish each provider claim across retries. No address, message, or provider response is retained.
CREATE TABLE result_notice_mail_attempt (
    claim_id BINARY(16) NOT NULL PRIMARY KEY,
    mail_id BINARY(16) NOT NULL,
    claimed_at DATETIME(6) NOT NULL,
    outcome VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    outcome_at DATETIME(6) NULL,
    KEY ix_result_notice_attempt_mail (mail_id,claimed_at,claim_id),
    FOREIGN KEY (mail_id) REFERENCES result_notice_mail(id)
) ENGINE=InnoDB;

-- Earlier terminal attempts cannot be reconstructed. Preserve only unresolved claims with actual evidence.
INSERT INTO result_notice_mail_attempt (claim_id,mail_id,claimed_at,outcome,outcome_at)
SELECT claim_id,id,last_attempt_at,state,NULL FROM result_notice_mail
WHERE state IN ('CLAIMED','UNKNOWN') AND claim_id IS NOT NULL AND last_attempt_at IS NOT NULL;
