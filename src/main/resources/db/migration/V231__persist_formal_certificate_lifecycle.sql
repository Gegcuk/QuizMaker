-- V230 is owned by the certificate eligibility repair. Keep issuance facts and
-- the initial issuer's unique opportunity while allowing one current successor.
ALTER TABLE formal_exam_certificates
    ADD COLUMN predecessor_id BINARY(16) NULL,
    ADD COLUMN expires_at DATETIME(6) NULL,
    ADD COLUMN current_slot TINYINT NULL DEFAULT 1,
    ADD COLUMN initial_slot TINYINT GENERATED ALWAYS AS (IF(predecessor_id IS NULL, 1, NULL)) STORED,
    ADD UNIQUE KEY uq_formal_certificate_initial (assignment_id, participant_id, initial_slot),
    ADD UNIQUE KEY uq_formal_certificate_current (assignment_id, participant_id, current_slot),
    ADD UNIQUE KEY uq_formal_certificate_successor (predecessor_id),
    ADD CONSTRAINT fk_formal_certificate_predecessor FOREIGN KEY (predecessor_id) REFERENCES formal_exam_certificates(id),
    ADD CONSTRAINT ck_formal_certificate_current_slot CHECK (current_slot IS NULL OR current_slot = 1),
    DROP INDEX uq_formal_certificate_opportunity;

CREATE TABLE formal_certificate_transitions (
    event_id BINARY(16) NOT NULL PRIMARY KEY,
    requested_certificate_id BINARY(16) NOT NULL,
    certificate_id BINARY(16) NOT NULL UNIQUE,
    result_id BINARY(16) NOT NULL,
    result_version BIGINT NOT NULL,
    replacement_id BINARY(16) NULL UNIQUE,
    reason_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL,
    recorded_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_certificate_transition_request FOREIGN KEY (requested_certificate_id)
        REFERENCES formal_exam_certificates(id),
    CONSTRAINT fk_certificate_transition_old FOREIGN KEY (certificate_id) REFERENCES formal_exam_certificates(id),
    CONSTRAINT fk_certificate_transition_replacement FOREIGN KEY (replacement_id) REFERENCES formal_exam_certificates(id),
    CONSTRAINT fk_certificate_transition_result FOREIGN KEY (result_id, result_version)
        REFERENCES result_selection_version(result_id, version),
    CONSTRAINT ck_certificate_transition_reason CHECK (replacement_id IS NULL OR reason_code IS NULL),
    CONSTRAINT ck_certificate_transition_version CHECK (result_version > 1)
) ENGINE=InnoDB;

CREATE TABLE formal_certificate_reason_clarifications (
    evidence_id BINARY(16) NOT NULL PRIMARY KEY,
    revocation_event_id BINARY(16) NOT NULL UNIQUE,
    reason_code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_certificate_clarification_revocation FOREIGN KEY (revocation_event_id)
        REFERENCES formal_certificate_transitions(event_id)
) ENGINE=InnoDB;
