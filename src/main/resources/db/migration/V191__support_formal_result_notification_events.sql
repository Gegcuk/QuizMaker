-- Retain the v1 envelope, event IDs and historical practice masks.
ALTER TABLE attempt_result_notification_event
    ADD COLUMN release_mode VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'IMMEDIATE',
    DROP CHECK chk_notification_v1,
    ADD CONSTRAINT chk_notification_release_mode CHECK (schema_version=1 AND event_kind='RESULT_OPENED'
        AND source_kind='RESULT_RELEASE' AND source_version=1 AND id=source_id
        AND ((release_mode='IMMEDIATE' AND category_mask IN (1,3))
          OR (release_mode IN ('MANUAL','SCHEDULED') AND category_mask IN (0,1,2,3))));
