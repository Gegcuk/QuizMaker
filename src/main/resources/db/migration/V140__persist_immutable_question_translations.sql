CREATE TABLE question_translation_streams (
    question_revision_id BINARY(16) NOT NULL PRIMARY KEY,
    CONSTRAINT fk_translation_stream_revision FOREIGN KEY (question_revision_id) REFERENCES question_revisions(id)
) ENGINE=InnoDB;

CREATE TABLE question_translation_versions (
    id BINARY(16) NOT NULL PRIMARY KEY,
    question_revision_id BINARY(16) NOT NULL,
    language CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version INT NOT NULL,
    schema_version SMALLINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    complete BOOLEAN NOT NULL,
    material JSON NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uq_translation_version UNIQUE (question_revision_id, language, version),
    CONSTRAINT uq_translation_command UNIQUE (question_revision_id, command_id),
    CONSTRAINT fk_translation_version_stream FOREIGN KEY (question_revision_id)
        REFERENCES question_translation_streams(question_revision_id),
    CONSTRAINT chk_translation_version CHECK (version > 0 AND schema_version = 1),
    CONSTRAINT chk_translation_material CHECK (JSON_TYPE(material) = 'OBJECT' AND complete IN (0, 1))
) ENGINE=InnoDB;

CREATE TRIGGER trg_question_translation_immutable
    BEFORE UPDATE ON question_translation_versions
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Question translation versions are immutable';
