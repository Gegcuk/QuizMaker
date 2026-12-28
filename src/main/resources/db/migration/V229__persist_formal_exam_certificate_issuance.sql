-- The result release and its issuance wake-up commit together. A worker can recover
-- even if the releasing process stops before running the post-commit callback.
CREATE TABLE formal_exam_certificate_work (
    release_id BINARY(16) NOT NULL PRIMARY KEY,
    due_at DATETIME(6) NOT NULL,
    KEY ix_formal_certificate_work_due (due_at, release_id),
    CONSTRAINT fk_formal_certificate_work_release FOREIGN KEY (release_id) REFERENCES attempt_result_release(id)
) ENGINE=InnoDB;

CREATE TABLE formal_exam_certificates (
    id BINARY(16) NOT NULL PRIMARY KEY,
    schema_version SMALLINT NOT NULL,
    assignment_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    finalized_at DATETIME(6) NOT NULL,
    result_id BINARY(16) NOT NULL,
    result_version BIGINT NOT NULL,
    release_id BINARY(16) NOT NULL,
    release_version SMALLINT NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    certificate_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uq_formal_certificate_opportunity (assignment_id, participant_id),
    CONSTRAINT fk_formal_certificate_opportunity FOREIGN KEY (assignment_id, participant_id)
        REFERENCES formal_exam_opportunities(assignment_id, participant_id),
    CONSTRAINT fk_formal_certificate_result_version FOREIGN KEY (result_id, result_version)
        REFERENCES result_selection_version(result_id, version),
    CONSTRAINT fk_formal_certificate_release FOREIGN KEY (release_id) REFERENCES attempt_result_release(id),
    CONSTRAINT ck_formal_certificate_initial_version CHECK (
        schema_version = 1 AND release_version = 1 AND result_version > 0
        AND certificate_status = 'ISSUED' AND issued_at >= finalized_at)
) ENGINE=InnoDB;
