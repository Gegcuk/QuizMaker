CREATE TABLE live_scoring_work (
    response_id BINARY(16) NOT NULL PRIMARY KEY,
    ready_at DATETIME(6) NOT NULL,
    KEY ix_live_scoring_ready (ready_at, response_id),
    CONSTRAINT fk_live_scoring_work_response FOREIGN KEY (response_id)
        REFERENCES live_round_responses(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE live_scoring_backfill (
    id TINYINT NOT NULL PRIMARY KEY,
    after_response_id BINARY(16) NULL,
    rescan_required BOOLEAN NOT NULL DEFAULT FALSE,
    complete BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_live_scoring_backfill_singleton CHECK (id = 1)
) ENGINE=InnoDB;

INSERT INTO live_scoring_backfill (id) VALUES (1);
