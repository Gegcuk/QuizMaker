ALTER TABLE question_translation_versions
    ADD UNIQUE KEY uq_translation_exact_source (question_revision_id, language, id);

CREATE TABLE attempt_practice_language_capture (
    attempt_id BINARY(16) PRIMARY KEY,
    switching_enabled BOOLEAN NOT NULL,
    CONSTRAINT fk_practice_language_attempt FOREIGN KEY (attempt_id)
        REFERENCES attempt_participant_subject(attempt_id),
    CONSTRAINT ck_practice_language_switching CHECK (switching_enabled IN (0,1))
) ENGINE=InnoDB;

CREATE TABLE attempt_practice_language_option (
    attempt_id BINARY(16) NOT NULL,
    language CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    mixed BOOLEAN NOT NULL,
    PRIMARY KEY (attempt_id,language),
    CONSTRAINT fk_practice_option_capture FOREIGN KEY (attempt_id)
        REFERENCES attempt_practice_language_capture(attempt_id),
    CONSTRAINT ck_practice_option_mixed CHECK (mixed IN (0,1))
) ENGINE=InnoDB;

CREATE TABLE attempt_practice_language_question (
    attempt_id BINARY(16) NOT NULL,
    language CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    question_revision_id BINARY(16) NOT NULL,
    translation_version_id BINARY(16) NULL,
    PRIMARY KEY (attempt_id,language,question_revision_id),
    CONSTRAINT fk_practice_question_language FOREIGN KEY (attempt_id,language)
        REFERENCES attempt_practice_language_option(attempt_id,language),
    CONSTRAINT fk_practice_question_revision FOREIGN KEY (question_revision_id)
        REFERENCES question_revisions(id),
    CONSTRAINT fk_practice_question_translation FOREIGN KEY (question_revision_id,language,translation_version_id)
        REFERENCES question_translation_versions(question_revision_id,language,id)
) ENGINE=InnoDB;

CREATE TABLE attempt_practice_language_selection (
    attempt_id BINARY(16) NOT NULL,
    language_version BIGINT NOT NULL,
    language CHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    command_id BINARY(16) NULL,
    PRIMARY KEY (attempt_id,language_version),
    CONSTRAINT uq_practice_language_command UNIQUE (attempt_id,command_id),
    CONSTRAINT fk_practice_selection_language FOREIGN KEY (attempt_id,language)
        REFERENCES attempt_practice_language_option(attempt_id,language),
    CONSTRAINT ck_practice_selection_version CHECK (
        (language_version=1 AND command_id IS NULL) OR (language_version>1 AND command_id IS NOT NULL))
) ENGINE=InnoDB;

CREATE TRIGGER practice_language_capture_no_update BEFORE UPDATE ON attempt_practice_language_capture
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable practice language capture';
CREATE TRIGGER practice_language_option_no_update BEFORE UPDATE ON attempt_practice_language_option
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable practice language option';
CREATE TRIGGER practice_language_question_no_update BEFORE UPDATE ON attempt_practice_language_question
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable practice language question';
CREATE TRIGGER practice_language_selection_no_update BEFORE UPDATE ON attempt_practice_language_selection
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable practice language selection';
