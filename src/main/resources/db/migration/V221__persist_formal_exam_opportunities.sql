-- Certificate opportunity scope is the same assignment and participant as the allowance guard.
CREATE TABLE formal_exam_opportunities (
    assignment_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    publication_id BINARY(16) NOT NULL,
    first_attempt_id BINARY(16) NOT NULL,
    first_started_at DATETIME(6) NOT NULL,
    finalized_at DATETIME(6),
    finalization_reason VARCHAR(24) CHARACTER SET ascii,
    finalize_key BINARY(16),
    PRIMARY KEY (assignment_id, participant_id),
    UNIQUE KEY uq_exam_opportunity_first_attempt (first_attempt_id),
    CONSTRAINT fk_exam_opportunity_first_start FOREIGN KEY (assignment_id, first_attempt_id, publication_id)
        REFERENCES attempt_assignment_start_binding(assignment_id, attempt_id, assignment_version_id),
    CONSTRAINT ck_exam_opportunity_finality CHECK (
        (finalized_at IS NULL AND finalization_reason IS NULL AND finalize_key IS NULL)
        OR (finalized_at IS NOT NULL AND finalized_at >= first_started_at AND finalization_reason IS NOT NULL
            AND finalization_reason IN ('LEARNER', 'SUCCESS', 'EXHAUSTED', 'WINDOW_CLOSED')
            AND ((finalization_reason = 'LEARNER' AND finalize_key IS NOT NULL)
                 OR (finalization_reason <> 'LEARNER' AND finalize_key IS NULL)))
    )
) ENGINE=InnoDB;

CREATE TABLE formal_exam_risk_offers (
    assignment_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    offer_id BINARY(16) NOT NULL UNIQUE,
    result_id BINARY(16) NOT NULL,
    result_version BIGINT NOT NULL,
    deadline DATETIME(6) NOT NULL,
    PRIMARY KEY (assignment_id, participant_id),
    CONSTRAINT fk_exam_risk_offer_opportunity FOREIGN KEY (assignment_id, participant_id)
        REFERENCES formal_exam_opportunities(assignment_id, participant_id),
    CONSTRAINT fk_exam_risk_offer_result FOREIGN KEY (result_id, result_version)
        REFERENCES result_selection_version(result_id, version)
) ENGINE=InnoDB;

-- Receipt for a score disclosed only to its participant through an explicitly opted-in exam.
-- The official result release remains independently recorded in attempt_result_release.
CREATE TABLE formal_exam_early_scores (
    result_id BINARY(16) NOT NULL PRIMARY KEY,
    disclosure_id BINARY(16) NOT NULL UNIQUE,
    CONSTRAINT fk_exam_early_score_result FOREIGN KEY (result_id) REFERENCES attempt_automatic_result(id)
) ENGINE=InnoDB;
