-- The existing single-publication shape and fingerprint remain readable without backfill.
ALTER TABLE learning_session
    DROP CHECK chk_learning_session_source,
    MODIFY quiz_id BINARY(16) NULL,
    MODIFY quiz_revision_id BINARY(16) NULL,
    MODIFY source_schema_version SMALLINT NULL,
    ADD COLUMN set_id BINARY(16) NULL,
    ADD CONSTRAINT fk_learning_session_set FOREIGN KEY (learner_id,set_id) REFERENCES learning_set(learner_id,id),
    ADD CONSTRAINT chk_learning_session_source CHECK (source_version=1 AND (
        (source_kind='QUIZ_REVISION' AND set_id IS NULL AND quiz_id IS NOT NULL
            AND quiz_revision_id IS NOT NULL AND source_schema_version IS NOT NULL AND source_schema_version BETWEEN 1 AND 3)
        OR (source_kind='NESTED_SET' AND set_id IS NOT NULL AND quiz_id IS NULL
            AND quiz_revision_id IS NULL AND source_schema_version IS NULL)));

ALTER TABLE learning_form_item
    DROP FOREIGN KEY fk_learning_form_item_form,
    DROP INDEX uq_learning_form_item,
    ADD COLUMN session_item_id BINARY(16) NULL,
    ADD COLUMN single_revision_id BINARY(16) GENERATED ALWAYS AS (
        IF(session_item_id IS NULL,quiz_revision_id,NULL)) STORED,
    ADD UNIQUE KEY uq_learning_form_occurrence (form_id,quiz_revision_id,source_item_id),
    ADD UNIQUE KEY uq_learning_form_session_item (form_id,session_item_id),
    ADD CONSTRAINT fk_learning_form_item_form_id FOREIGN KEY (form_id) REFERENCES learning_form(id);

ALTER TABLE learning_form
    DROP CHECK chk_learning_form_version,
    MODIFY quiz_revision_id BINARY(16) NULL,
    ADD CONSTRAINT chk_learning_form_version CHECK (
        (schema_version=1 AND fingerprint_version=1 AND quiz_revision_id IS NOT NULL)
        OR (schema_version=2 AND fingerprint_version=2 AND quiz_revision_id IS NULL));

ALTER TABLE learning_form_item ADD CONSTRAINT fk_learning_form_item_single_revision
    FOREIGN KEY (form_id,single_revision_id) REFERENCES learning_form(id,quiz_revision_id);
