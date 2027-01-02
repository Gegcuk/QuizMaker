-- Only new admissions capture the dynamic exclusion set. No inferred empty sets on V238 forms.
-- The head protects the complete decision prefix, including a stop that adds no form item.
CREATE TABLE attempt_adaptive_admission (
    form_id BINARY(16) PRIMARY KEY,
    excluded_at_start JSON NOT NULL,
    decision_count SMALLINT NOT NULL DEFAULT 0,
    head_digest BINARY(32) NOT NULL,
    CONSTRAINT fk_adaptive_admission_form FOREIGN KEY (form_id) REFERENCES attempt_adaptive_configurations(form_id),
    CONSTRAINT ck_adaptive_admission CHECK (JSON_TYPE(excluded_at_start)='ARRAY' AND decision_count BETWEEN 0 AND 21)
) ENGINE=InnoDB;

-- Insert-only domain evidence. Each step identifies the one additional accepted answer.
-- Unique steps survive expiry of the caller's command receipt and the separate trace event.
CREATE TABLE attempt_adaptive_decision (
    form_id BINARY(16) NOT NULL,
    decision_id BINARY(16) NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    evidence_version SMALLINT NOT NULL,
    strategy_version SMALLINT NOT NULL,
    configuration_fingerprint BINARY(32) NOT NULL,
    expected_state_version BIGINT NOT NULL,
    expected_form_version SMALLINT NOT NULL,
    accepted_response_id BINARY(16) NULL,
    input_fingerprint BINARY(32) NOT NULL,
    appended_item_id BINARY(16) NULL,
    reason VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    requested_grade SMALLINT NULL,
    selected_grade SMALLINT NULL,
    trace_event_id BINARY(16) NOT NULL,
    PRIMARY KEY (form_id, decision_id),
    UNIQUE KEY uq_adaptive_step (form_id, expected_form_version),
    UNIQUE KEY uq_adaptive_item (form_id, appended_item_id),
    UNIQUE KEY uq_adaptive_answer (accepted_response_id),
    UNIQUE KEY uq_adaptive_trace (trace_event_id),
    CONSTRAINT fk_adaptive_step_admission FOREIGN KEY (form_id) REFERENCES attempt_adaptive_admission(form_id),
    CONSTRAINT fk_adaptive_step_scope FOREIGN KEY (attempt_id,form_id) REFERENCES attempt_trace_stream(attempt_id,form_id),
    CONSTRAINT fk_adaptive_step_item FOREIGN KEY (form_id,appended_item_id) REFERENCES attempt_form_item(form_id,id),
    CONSTRAINT fk_adaptive_step_answer FOREIGN KEY (accepted_response_id) REFERENCES attempt_accepted_response(id),
    CONSTRAINT ck_adaptive_step CHECK (evidence_version=1 AND strategy_version IN (1,2)
        AND expected_state_version>0 AND expected_form_version BETWEEN 0 AND 20
        AND (accepted_response_id IS NULL)=(expected_form_version=0)),
    CONSTRAINT ck_adaptive_outcome CHECK (
        (appended_item_id IS NOT NULL AND expected_form_version<20
            AND requested_grade IS NOT NULL AND requested_grade BETWEEN 1 AND 5
            AND selected_grade IS NOT NULL AND selected_grade BETWEEN 1 AND 5
            AND ((expected_form_version=0 AND CAST(reason AS BINARY)='FIRST')
                OR (expected_form_version>0 AND CAST(reason AS BINARY) IN ('AFTER_CORRECT','AFTER_INCORRECT'))))
        OR (appended_item_id IS NULL AND requested_grade IS NULL AND selected_grade IS NULL
            AND ((strategy_version=1 AND expected_form_version>=5 AND CAST(reason AS BINARY)='MASTERY')
                OR (expected_form_version=20 AND CAST(reason AS BINARY)='ITEM_LIMIT')
                OR (strategy_version=2 AND expected_form_version>0 AND CAST(reason AS BINARY)='SCORE_THRESHOLD'))))
) ENGINE=InnoDB;

ALTER TABLE attempt_trace_event DROP CHECK chk_trace_event_type,
    ADD CONSTRAINT chk_trace_event_type CHECK (CAST(event_type AS BINARY) IN
       ('ATTEMPT_STARTED','FORM_CREATED','QUESTION_DELIVERED','ANSWER_SUBMITTED','ANSWER_LOCKED',
        'ATTEMPT_SUBMITTED','AUTOMATIC_GRADE_PRODUCED','RESULT_RELEASED','DRAFT_SAVED','DRAFT_DELETED',
        'ITEM_NAVIGATED','ATTEMPT_EXPIRED','BRANCH_DECIDED','ATTEMPT_CANCELLED','HINT_REQUESTED','ADAPTIVE_DECIDED'));
