-- Section policy evidence is bound to an existing immutable revision. No legacy backfill.
CREATE TABLE section_execution_policies (
    revision_id BINARY(16) NOT NULL,
    id BINARY(16) NOT NULL,
    policy_version SMALLINT NOT NULL,
    policy_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    canonical_policy MEDIUMTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    published_at DATETIME(6) NOT NULL,
    PRIMARY KEY (revision_id, id),
    UNIQUE KEY uq_section_execution_policy_hash (revision_id, policy_hash),
    CONSTRAINT fk_section_execution_policy_revision FOREIGN KEY (revision_id) REFERENCES quiz_revisions(id),
    CONSTRAINT ck_section_execution_policy_version CHECK (policy_version > 0),
    CONSTRAINT ck_section_execution_policy_hash CHECK (policy_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT ck_section_execution_policy_json CHECK (JSON_VALID(canonical_policy))
) ENGINE=InnoDB;

CREATE TABLE section_execution_policy_receipts (
    revision_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    policy_id BINARY(16) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (revision_id, actor_id, command_id),
    CONSTRAINT fk_section_execution_policy_receipt FOREIGN KEY (revision_id, policy_id)
        REFERENCES section_execution_policies(revision_id, id),
    CONSTRAINT ck_section_execution_policy_request_hash CHECK (request_hash REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB;

CREATE TRIGGER section_execution_policy_no_update BEFORE UPDATE ON section_execution_policies
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Section execution policy is immutable';

CREATE TRIGGER section_execution_policy_receipt_no_update BEFORE UPDATE ON section_execution_policy_receipts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Section execution policy receipt is immutable';
