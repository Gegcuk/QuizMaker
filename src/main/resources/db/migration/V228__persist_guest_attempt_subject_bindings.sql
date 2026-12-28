-- Preserve the original attempt key and authenticated-user FK. Both writers share
-- the same slot so concurrent user and guest binds cannot both win.
ALTER TABLE attempt_participant_subject
    DROP CHECK chk_attempt_subject_type,
    MODIFY user_id BINARY(16) NULL,
    ADD COLUMN guest_subject_id BINARY(16) NULL,
    ADD COLUMN guest_entry_id BINARY(16) NULL,
    ADD COLUMN guest_resource_family VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN guest_resource_id BINARY(16) NULL,
    ADD COLUMN guest_publication_id BINARY(16) NULL,
    ADD COLUMN guest_admission_expires_at DATETIME(6) NULL,
    ADD INDEX ix_attempt_guest_expiry (subject_type, guest_admission_expires_at, attempt_id),
    ADD CONSTRAINT chk_attempt_subject_identity CHECK (
        (CAST(subject_type AS BINARY) = CAST('AUTHENTICATED_USER' AS BINARY) AND user_id IS NOT NULL
            AND guest_subject_id IS NULL AND guest_entry_id IS NULL AND guest_resource_family IS NULL
            AND guest_resource_id IS NULL AND guest_publication_id IS NULL AND guest_admission_expires_at IS NULL)
        OR
        (CAST(subject_type AS BINARY) = CAST('CAPABILITY_GUEST' AS BINARY) AND user_id IS NULL
            AND guest_subject_id IS NOT NULL AND guest_entry_id IS NOT NULL
            AND guest_resource_family IS NOT NULL
            AND CAST(guest_resource_family AS BINARY) IN (CAST('PRACTICE' AS BINARY), CAST('EXAM' AS BINARY))
            AND guest_resource_id IS NOT NULL AND guest_publication_id IS NOT NULL AND guest_admission_expires_at IS NOT NULL)
    );
