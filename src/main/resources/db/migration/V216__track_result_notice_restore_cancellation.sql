-- A recipient erasure remains at its history position until its last cancellation page commits.
ALTER TABLE result_notice_restore_checkpoint
    ADD COLUMN cancellation_command BINARY(16) NULL,
    ADD COLUMN after_delivery BINARY(16) NULL,
    ADD CONSTRAINT ck_result_notice_restore_cancellation
        CHECK ((cancellation_command IS NULL) = (after_delivery IS NULL));
