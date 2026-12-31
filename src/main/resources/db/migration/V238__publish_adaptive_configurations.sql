-- No implicit Adaptive configuration for existing revisions or forms.
CREATE TABLE quiz_adaptive_configurations (
    id BINARY(16) PRIMARY KEY,
    quiz_id BINARY(16) NOT NULL,
    quiz_revision_id BINARY(16) NOT NULL,
    strategy_version SMALLINT NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    definition JSON NOT NULL,
    published_by BINARY(16) NOT NULL,
    published_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_adaptive_definition (quiz_revision_id, fingerprint),
    UNIQUE KEY uq_adaptive_revision (id, quiz_revision_id),
    UNIQUE KEY uq_adaptive_quiz (id, quiz_id),
    CONSTRAINT fk_adaptive_publication FOREIGN KEY (quiz_id, quiz_revision_id)
        REFERENCES quiz_publications(quiz_id, revision_id),
    CONSTRAINT ck_adaptive_definition CHECK (strategy_version IN (1,2) AND JSON_TYPE(definition)='OBJECT'
        AND fingerprint REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB;

-- Several commands can legitimately converge on one immutable configuration.
CREATE TABLE quiz_adaptive_receipts (
    quiz_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    quiz_publication_version BIGINT NOT NULL,
    configuration_id BINARY(16) NOT NULL,
    PRIMARY KEY (quiz_id, actor_id, command_id),
    CONSTRAINT fk_adaptive_receipt FOREIGN KEY (configuration_id, quiz_id)
        REFERENCES quiz_adaptive_configurations(id, quiz_id),
    CONSTRAINT ck_adaptive_publication_version CHECK (quiz_publication_version>0)
) ENGINE=InnoDB;

CREATE TABLE attempt_adaptive_configurations (
    form_id BINARY(16) PRIMARY KEY,
    quiz_revision_id BINARY(16) NOT NULL,
    configuration_id BINARY(16) NOT NULL,
    CONSTRAINT fk_adaptive_form FOREIGN KEY (form_id, quiz_revision_id)
        REFERENCES attempt_form(id, quiz_revision_id),
    CONSTRAINT fk_adaptive_exact_config FOREIGN KEY (configuration_id, quiz_revision_id)
        REFERENCES quiz_adaptive_configurations(id, quiz_revision_id)
) ENGINE=InnoDB;

-- A later publication may add a definition, never replace one or move an existing form.
DELIMITER $$
CREATE TRIGGER adaptive_configuration_no_update BEFORE UPDATE ON quiz_adaptive_configurations
FOR EACH ROW BEGIN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Adaptive configuration is immutable'; END$$
CREATE TRIGGER adaptive_configuration_no_delete BEFORE DELETE ON quiz_adaptive_configurations
FOR EACH ROW BEGIN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Adaptive configuration is retained'; END$$
CREATE TRIGGER adaptive_form_no_update BEFORE UPDATE ON attempt_adaptive_configurations
FOR EACH ROW BEGIN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Adaptive form binding is immutable'; END$$
CREATE TRIGGER adaptive_receipt_no_update BEFORE UPDATE ON quiz_adaptive_receipts
FOR EACH ROW BEGIN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Adaptive publication receipt is immutable'; END$$
DELIMITER ;
