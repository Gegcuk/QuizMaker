-- Initial issuance can continue using the default while existing chains are backfilled.
ALTER TABLE formal_exam_certificates ADD COLUMN latest_slot TINYINT NULL DEFAULT 1;

UPDATE formal_exam_certificates c
JOIN formal_exam_certificates successor ON successor.predecessor_id=c.id
SET c.latest_slot=NULL;

ALTER TABLE formal_exam_certificates
    ADD UNIQUE KEY uq_formal_certificate_latest (assignment_id, participant_id, latest_slot),
    ADD CONSTRAINT ck_formal_certificate_latest CHECK (
        (latest_slot IS NULL OR latest_slot = 1) AND (current_slot IS NULL OR latest_slot IS NOT NULL));

-- A restored eligibility creates a new receipt linked to the original revocation.
-- The terminal receipt continues to determine the old certificate's status.
ALTER TABLE formal_certificate_transitions
    ADD COLUMN restored_from_event_id BINARY(16) NULL,
    ADD COLUMN terminal_slot TINYINT GENERATED ALWAYS AS (IF(restored_from_event_id IS NULL, 1, NULL)) STORED,
    ADD UNIQUE KEY uq_formal_certificate_terminal_transition (certificate_id, terminal_slot),
    ADD UNIQUE KEY uq_formal_certificate_reissue (restored_from_event_id),
    ADD CONSTRAINT fk_formal_certificate_reissue_revocation FOREIGN KEY (restored_from_event_id)
        REFERENCES formal_certificate_transitions(event_id),
    ADD CONSTRAINT ck_formal_certificate_reissue_replacement CHECK (
        restored_from_event_id IS NULL OR (replacement_id IS NOT NULL AND restored_from_event_id <> event_id)),
    DROP INDEX certificate_id;
