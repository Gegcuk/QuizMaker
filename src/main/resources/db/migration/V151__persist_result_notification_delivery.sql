-- #800. References only: no copied grades, addresses, messages or certificate reasons.
CREATE TABLE result_notice (
    event_id BINARY(16) NOT NULL PRIMARY KEY,
    recipient_id BINARY(16) NOT NULL,
    quiz_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    target_id BINARY(16) NOT NULL,
    kind VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    read_at DATETIME(6) NULL,
    clarifies_event_id BINARY(16) NULL,
    KEY ix_result_notice_recipient (recipient_id,occurred_at,event_id),
    KEY ix_result_notice_clarification (recipient_id,clarifies_event_id,target_id),
    FOREIGN KEY (recipient_id) REFERENCES users(user_id)
) ENGINE=InnoDB;

CREATE TABLE result_notice_receipt (
    event_id BINARY(16) NOT NULL PRIMARY KEY,
    FOREIGN KEY (event_id) REFERENCES result_notice(event_id)
) ENGINE=InnoDB;

-- This row serializes preference changes, intent creation and dispatch claims for a recipient.
CREATE TABLE result_notice_preferences (
    recipient_id BINARY(16) NOT NULL PRIMARY KEY,
    score_enabled_at DATETIME(6) NULL,
    certificate_enabled_at DATETIME(6) NULL,
    FOREIGN KEY (recipient_id) REFERENCES users(user_id)
) ENGINE=InnoDB;

CREATE TABLE result_notice_mail (
    id BINARY(16) NOT NULL PRIMARY KEY,
    event_id BINARY(16) NOT NULL,
    recipient_id BINARY(16) NOT NULL,
    target_id BINARY(16) NOT NULL,
    channel VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_at DATETIME(6) NOT NULL,
    source_version BIGINT NOT NULL,
    suppressed BOOLEAN NOT NULL,
    state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    next_due DATETIME(6) NULL,
    retry_until DATETIME(6) NULL,
    last_attempt_at DATETIME(6) NULL,
    claim_id BINARY(16) NULL,
    ended_at DATETIME(6) NULL,
    KEY ix_result_notice_mail_due (state,next_due,id),
    KEY ix_result_notice_mail_target (recipient_id,channel,target_id,source_version,id),
    UNIQUE KEY uq_result_notice_mail_event (event_id),
    KEY ix_result_notice_mail_ended (ended_at,id),
    FOREIGN KEY (event_id) REFERENCES result_notice(event_id),
    FOREIGN KEY (recipient_id) REFERENCES result_notice_preferences(recipient_id)
) ENGINE=InnoDB;

CREATE TABLE result_notice_operator_quiz (
    operator_id BINARY(16) NOT NULL,
    quiz_id BINARY(16) NOT NULL,
    PRIMARY KEY (operator_id,quiz_id),
    FOREIGN KEY (operator_id) REFERENCES users(user_id),
    FOREIGN KEY (quiz_id) REFERENCES quizzes(quiz_id)
) ENGINE=InnoDB;

CREATE TABLE result_notice_manual_mail (
    mail_id BINARY(16) NOT NULL PRIMARY KEY,
    actor_id BINARY(16) NOT NULL,
    claimed_at DATETIME(6) NOT NULL,
    FOREIGN KEY (mail_id) REFERENCES result_notice_mail(id)
) ENGINE=InnoDB;

INSERT INTO permissions (permission_name,description,resource,action)
VALUES ('RESULT_NOTICE_MAIL_RETRY','Manually retry an exhausted result notice within an explicit quiz grant',
        'result-notice','mail-retry');
