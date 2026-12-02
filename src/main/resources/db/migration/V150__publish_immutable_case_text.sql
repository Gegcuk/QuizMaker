-- Existing reference-only cases retain their rows; only complete new revisions have content receipts.
ALTER TABLE quiz_revision_cases
    ADD UNIQUE KEY uq_revision_case_stimulus (quiz_revision_id, id, stimulus_revision_id);

CREATE TABLE quiz_case_content_publications (
    quiz_revision_id BINARY(16) NOT NULL PRIMARY KEY,
    published_by BINARY(16) NOT NULL,
    source_fingerprint BINARY(32) NOT NULL,
    CONSTRAINT fk_case_content_publication_revision FOREIGN KEY (quiz_revision_id) REFERENCES quiz_revisions(id)
) ENGINE=InnoDB;

CREATE TABLE quiz_case_stimulus_texts (
    stimulus_revision_id BINARY(16) NOT NULL PRIMARY KEY,
    schema_version SMALLINT NOT NULL,
    passage TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    CONSTRAINT chk_case_text_content CHECK (schema_version = 1 AND OCTET_LENGTH(passage) BETWEEN 1 AND 32768)
) ENGINE=InnoDB;

CREATE TABLE quiz_revision_case_texts (
    quiz_revision_id BINARY(16) NOT NULL,
    case_id BINARY(16) NOT NULL,
    stimulus_revision_id BINARY(16) NOT NULL,
    source_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- Provenance only. Ordinary removal of a personal source must not cascade to published evidence.
    source_document_id BINARY(16) NULL,
    source_version BIGINT NULL,
    PRIMARY KEY (quiz_revision_id, case_id),
    CONSTRAINT fk_case_text_publication FOREIGN KEY (quiz_revision_id)
        REFERENCES quiz_case_content_publications(quiz_revision_id),
    CONSTRAINT fk_case_text_stimulus FOREIGN KEY (quiz_revision_id, case_id, stimulus_revision_id)
        REFERENCES quiz_revision_cases(quiz_revision_id, id, stimulus_revision_id),
    CONSTRAINT fk_case_text_payload FOREIGN KEY (stimulus_revision_id)
        REFERENCES quiz_case_stimulus_texts(stimulus_revision_id),
    CONSTRAINT chk_case_text_source CHECK (
        (source_kind = 'DIRECT' AND source_document_id IS NULL AND source_version IS NULL)
        OR (source_kind = 'DOCUMENT' AND source_document_id IS NOT NULL AND source_version IS NOT NULL AND source_version >= 0))
) ENGINE=InnoDB;

CREATE TRIGGER case_content_publication_no_update BEFORE UPDATE ON quiz_case_content_publications
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Case content publication is immutable';
CREATE TRIGGER case_content_publication_no_delete BEFORE DELETE ON quiz_case_content_publications
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Case content publication is immutable';
CREATE TRIGGER case_stimulus_text_no_update BEFORE UPDATE ON quiz_case_stimulus_texts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published case passage is immutable';
CREATE TRIGGER case_stimulus_text_no_delete BEFORE DELETE ON quiz_case_stimulus_texts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published case passage is immutable';
CREATE TRIGGER revision_case_text_no_update BEFORE UPDATE ON quiz_revision_case_texts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published case text is immutable';
CREATE TRIGGER revision_case_text_no_delete BEFORE DELETE ON quiz_revision_case_texts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published case text is immutable';
