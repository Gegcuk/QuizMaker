-- Only structured forms written through the new boundary get layout evidence.
-- Existing fixed forms, including flat forms, need no rewrite or backfill.
ALTER TABLE quiz_revision_case_items
    ADD UNIQUE KEY uq_revision_case_member (quiz_revision_id, case_id, item_id);

CREATE TABLE attempt_form_structure (
    form_id BINARY(16) NOT NULL PRIMARY KEY,
    revision_id BINARY(16) NOT NULL,
    policy_id BINARY(16) NOT NULL,
    structure_version SMALLINT NOT NULL,
    section_count INT NOT NULL,
    case_count INT NOT NULL,
    UNIQUE KEY uq_form_structure_revision (form_id, revision_id),
    CONSTRAINT fk_form_structure_form FOREIGN KEY (form_id, revision_id) REFERENCES attempt_form(id, quiz_revision_id),
    CONSTRAINT fk_form_structure_policy FOREIGN KEY (revision_id, policy_id)
        REFERENCES section_execution_policies(revision_id, id),
    CONSTRAINT chk_form_structure_values CHECK (structure_version = 1 AND section_count >= 0 AND case_count >= 0)
) ENGINE=InnoDB;

CREATE TABLE attempt_form_section (
    form_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    section_id BINARY(16) NOT NULL,
    ordinal_slot INT NOT NULL,
    PRIMARY KEY (form_id, section_id),
    UNIQUE KEY uq_form_section_revision (form_id, revision_id, section_id),
    UNIQUE KEY uq_form_section_slot (form_id, ordinal_slot),
    CONSTRAINT fk_form_section_structure FOREIGN KEY (form_id, revision_id)
        REFERENCES attempt_form_structure(form_id, revision_id),
    CONSTRAINT fk_form_section_source FOREIGN KEY (revision_id, section_id)
        REFERENCES quiz_revision_sections(quiz_revision_id, id),
    CONSTRAINT chk_form_section_slot CHECK (ordinal_slot >= 0)
) ENGINE=InnoDB;

CREATE TABLE attempt_form_case (
    form_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    section_id BINARY(16) NOT NULL,
    case_id BINARY(16) NOT NULL,
    ordinal_slot INT NOT NULL,
    PRIMARY KEY (form_id, case_id),
    UNIQUE KEY uq_form_case_section (form_id, section_id, case_id),
    UNIQUE KEY uq_form_case_slot (form_id, ordinal_slot),
    CONSTRAINT fk_form_case_section FOREIGN KEY (form_id, revision_id, section_id)
        REFERENCES attempt_form_section(form_id, revision_id, section_id),
    CONSTRAINT fk_form_case_source FOREIGN KEY (revision_id, case_id, section_id)
        REFERENCES quiz_revision_cases(quiz_revision_id, id, section_id),
    CONSTRAINT chk_form_case_slot CHECK (ordinal_slot >= 0)
) ENGINE=InnoDB;

CREATE TABLE attempt_form_section_item (
    form_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    source_item_id BINARY(16) NOT NULL,
    section_id BINARY(16) NOT NULL,
    ordinal_slot INT NOT NULL,
    case_id BINARY(16) NULL,
    case_slot INT NULL,
    PRIMARY KEY (form_id, source_item_id),
    UNIQUE KEY uq_form_section_item_slot (form_id, ordinal_slot),
    UNIQUE KEY uq_form_case_item_slot (form_id, case_id, case_slot),
    CONSTRAINT fk_form_section_item_form_item FOREIGN KEY (form_id, source_item_id)
        REFERENCES attempt_form_item(form_id, source_item_id),
    CONSTRAINT fk_form_section_item_section FOREIGN KEY (form_id, revision_id, section_id)
        REFERENCES attempt_form_section(form_id, revision_id, section_id),
    CONSTRAINT fk_form_section_item_source FOREIGN KEY (revision_id, section_id, source_item_id)
        REFERENCES quiz_revision_section_items(quiz_revision_id, section_id, item_id),
    CONSTRAINT fk_form_section_item_case FOREIGN KEY (form_id, section_id, case_id)
        REFERENCES attempt_form_case(form_id, section_id, case_id),
    CONSTRAINT fk_form_section_item_case_source FOREIGN KEY (revision_id, case_id, source_item_id)
        REFERENCES quiz_revision_case_items(quiz_revision_id, case_id, item_id),
    CONSTRAINT chk_form_section_item_slots CHECK
        (ordinal_slot >= 0 AND ((case_id IS NULL AND case_slot IS NULL)
         OR (case_id IS NOT NULL AND case_slot IS NOT NULL AND case_slot >= 0)))
) ENGINE=InnoDB;

CREATE TRIGGER form_section_insert_guard BEFORE INSERT ON attempt_form_section
FOR EACH ROW
BEGIN
    DECLARE slots INT;
    SELECT section_count INTO slots FROM attempt_form_structure WHERE form_id = NEW.form_id;
    IF slots IS NULL OR NEW.ordinal_slot >= slots THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid form section slot';
    END IF;
END;

CREATE TRIGGER form_case_insert_guard BEFORE INSERT ON attempt_form_case
FOR EACH ROW
BEGIN
    DECLARE slots INT;
    SELECT case_count INTO slots FROM attempt_form_structure WHERE form_id = NEW.form_id;
    IF slots IS NULL OR NEW.ordinal_slot >= slots THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid form case slot';
    END IF;
END;

CREATE TRIGGER form_section_item_insert_guard BEFORE INSERT ON attempt_form_section_item
FOR EACH ROW
BEGIN
    DECLARE slots INT;
    SELECT item_count INTO slots FROM attempt_form WHERE id = NEW.form_id;
    IF slots IS NULL OR NEW.ordinal_slot >= slots THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid form section membership slot';
    END IF;
END;

CREATE TRIGGER form_structure_no_update BEFORE UPDATE ON attempt_form_structure
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form structure is immutable';
CREATE TRIGGER form_structure_no_delete BEFORE DELETE ON attempt_form_structure
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form structure is immutable';
CREATE TRIGGER form_section_no_update BEFORE UPDATE ON attempt_form_section
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form section is immutable';
CREATE TRIGGER form_section_no_delete BEFORE DELETE ON attempt_form_section
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form section is immutable';
CREATE TRIGGER form_case_no_update BEFORE UPDATE ON attempt_form_case
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form case is immutable';
CREATE TRIGGER form_case_no_delete BEFORE DELETE ON attempt_form_case
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form case is immutable';
CREATE TRIGGER form_section_item_no_update BEFORE UPDATE ON attempt_form_section_item
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form section membership is immutable';
CREATE TRIGGER form_section_item_no_delete BEFORE DELETE ON attempt_form_section_item
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Form section membership is immutable';
