-- Internal progress only. No cleanup is scheduled or backfilled by this migration.
CREATE TABLE attempt_answer_draft_cleanup (
    sweep_id BINARY(16) NOT NULL PRIMARY KEY,
    attempt_id BINARY(16) NOT NULL,
    after_item_id BINARY(16) NULL,
    examined_count BIGINT NOT NULL,
    removed_count BIGINT NOT NULL,
    complete BOOLEAN NOT NULL,
    CONSTRAINT fk_draft_cleanup_attempt FOREIGN KEY (attempt_id)
        REFERENCES attempt_lifecycle_state(attempt_id) ON DELETE CASCADE,
    CONSTRAINT chk_draft_cleanup_progress CHECK (
        complete IN (0, 1) AND removed_count >= 0 AND examined_count >= removed_count
        AND ((examined_count = 0 AND after_item_id IS NULL) OR (examined_count > 0 AND after_item_id IS NOT NULL))
    )
) ENGINE=InnoDB;
