-- A formal result correction records its effect while the selection scope is locked.
-- Earlier versions have no recorded cross-result ordering or selection effect.
CREATE TABLE result_selection_correction_effects (
    sequence_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id BINARY(16) NOT NULL UNIQUE,
    scope_id BINARY(16) NOT NULL,
    before_result_id BINARY(16) NULL,
    before_version BIGINT NULL,
    after_result_id BINARY(16) NULL,
    after_version BIGINT NULL,
    selection_changed BOOLEAN GENERATED ALWAYS AS (
        NOT ((before_result_id <=> after_result_id) AND (before_version <=> after_version))) STORED,
    KEY ix_selection_correction_latest (scope_id, selection_changed, sequence_id DESC),
    CONSTRAINT fk_selection_correction_event FOREIGN KEY (event_id) REFERENCES result_selection_version(event_id),
    CONSTRAINT fk_selection_correction_scope FOREIGN KEY (scope_id) REFERENCES result_selection_scope(id),
    CONSTRAINT fk_selection_correction_before FOREIGN KEY (before_result_id, before_version)
        REFERENCES result_selection_version(result_id, version),
    CONSTRAINT fk_selection_correction_after FOREIGN KEY (after_result_id, after_version)
        REFERENCES result_selection_version(result_id, version),
    CONSTRAINT ck_selection_correction_refs CHECK ((before_result_id IS NULL) = (before_version IS NULL)
        AND (after_result_id IS NULL) = (after_version IS NULL))
) ENGINE=InnoDB;

CREATE TABLE formal_certificate_unchanged_receipts (
    event_id BINARY(16) NOT NULL PRIMARY KEY,
    requested_certificate_id BINARY(16) NOT NULL,
    certificate_id BINARY(16) NOT NULL,
    CONSTRAINT fk_certificate_unchanged_event FOREIGN KEY (event_id)
        REFERENCES result_selection_correction_effects(event_id),
    CONSTRAINT fk_certificate_unchanged_requested FOREIGN KEY (requested_certificate_id)
        REFERENCES formal_exam_certificates(id),
    CONSTRAINT fk_certificate_unchanged_latest FOREIGN KEY (certificate_id) REFERENCES formal_exam_certificates(id)
) ENGINE=InnoDB;
