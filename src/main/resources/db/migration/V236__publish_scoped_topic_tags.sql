-- Existing tags, question_tags, quiz_tags and article_tags are legacy global data.
-- No author, group or organization can be inferred from those relationships.
-- Aggregate cutover inventory only. Existing clients can still add legacy records.
CREATE TABLE topic_legacy_inventory (
    classification VARCHAR(32) PRIMARY KEY,
    captured_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    tag_count BIGINT NOT NULL,
    question_links BIGINT NOT NULL,
    quiz_links BIGINT NOT NULL,
    article_links BIGINT NOT NULL,
    backfilled_count BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT INTO topic_legacy_inventory
    (classification, tag_count, question_links, quiz_links, article_links, backfilled_count)
SELECT 'LEGACY_GLOBAL_UNKNOWN_OWNER', (SELECT COUNT(*) FROM tags), (SELECT COUNT(*) FROM question_tags),
       (SELECT COUNT(*) FROM quiz_tags), (SELECT COUNT(*) FROM article_tags), 0;

CREATE TABLE topic_tags (
    id BINARY(16) PRIMARY KEY,
    scope_kind VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope_id BINARY(16) NOT NULL,
    display_name VARCHAR(50) NOT NULL,
    name_key VARBINARY(600) NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 1,
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    created_by BINARY(16) NOT NULL,
    create_command BINARY(16) NOT NULL,
    original_name VARCHAR(50) NOT NULL,
    CONSTRAINT chk_topic_scope CHECK (
        BINARY scope_kind IN ('PERSONAL_AUTHOR','ORGANIZATION','GROUP')
        AND (scope_kind <> 'PERSONAL_AUTHOR' OR scope_id=created_by)),
    CONSTRAINT chk_topic_values CHECK (row_version > 0 AND retired IN (0,1)
        AND LENGTH(name_key)>0 AND CHAR_LENGTH(display_name)>0),
    UNIQUE KEY uq_topic_name (scope_kind,scope_id,name_key),
    UNIQUE KEY uq_topic_create (created_by,create_command),
    KEY ix_topic_picker (scope_kind,scope_id,retired,name_key,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE question_topic_bindings (
    question_id BINARY(16) NOT NULL,
    topic_id BINARY(16) NOT NULL,
    PRIMARY KEY (question_id,topic_id),
    CONSTRAINT fk_topic_draft_question FOREIGN KEY (question_id) REFERENCES questions(id) ON DELETE CASCADE,
    CONSTRAINT fk_topic_binding FOREIGN KEY (topic_id) REFERENCES topic_tags(id)
) ENGINE=InnoDB;

-- Sorted UUIDs are part of the immutable question, independent of the live catalogue.
-- NULL retains the pre-topic representation and its publication fingerprint.
ALTER TABLE question_revisions
    ADD COLUMN topic_ids_v1 JSON NULL,
    ADD CONSTRAINT chk_revision_topics CHECK (topic_ids_v1 IS NULL OR
        (JSON_TYPE(topic_ids_v1)='ARRAY' AND JSON_LENGTH(topic_ids_v1) BETWEEN 1 AND 50));

DELIMITER $$
CREATE TRIGGER protect_topic_identity BEFORE UPDATE ON topic_tags
FOR EACH ROW
BEGIN
    IF OLD.retired OR NEW.row_version <> OLD.row_version + 1 OR NEW.id <> OLD.id
        OR NEW.scope_kind <> OLD.scope_kind OR NEW.scope_id <> OLD.scope_id
        OR NEW.created_by <> OLD.created_by OR NEW.create_command <> OLD.create_command
        OR BINARY NEW.original_name <> BINARY OLD.original_name THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid topic transition';
    END IF;
END$$
CREATE TRIGGER retain_topic_identity BEFORE DELETE ON topic_tags
FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Retire topics instead of deleting them';
END$$
CREATE TRIGGER protect_revision_topics BEFORE UPDATE ON question_revisions
FOR EACH ROW
BEGIN
    IF NOT (NEW.topic_ids_v1 <=> OLD.topic_ids_v1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Published topics cannot change';
    END IF;
END$$
DELIMITER ;
