-- #800. The scan position is independent of the provider retry schedule.
CREATE TABLE result_notice_mail_queue_sequence (
    id SMALLINT NOT NULL PRIMARY KEY,
    last_turn BIGINT NOT NULL
) ENGINE=InnoDB;

INSERT INTO result_notice_mail_queue_sequence (id,last_turn) VALUES (1,0);

ALTER TABLE result_notice_mail
    ADD COLUMN queue_deferred_at DATETIME(6) NULL,
    ADD COLUMN queue_turn BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN queue_order_at DATETIME(6)
        GENERATED ALWAYS AS (GREATEST(next_due,COALESCE(queue_deferred_at,next_due))) VIRTUAL,
    ADD KEY ix_result_notice_mail_queue_due (state,queue_order_at,queue_turn,id),
    ADD KEY ix_result_notice_mail_channel_due (channel,state,next_due,id);
