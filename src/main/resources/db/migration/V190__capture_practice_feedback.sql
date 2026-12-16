-- Extend the closed vocabularies from V148 and V182 before enabling any writer.
-- One HINT_REQUESTED event per command is the usage evidence. Its event ID is the receipt ID.
ALTER TABLE attempt_command_receipt DROP CHECK chk_receipt_operation,
    ADD CONSTRAINT chk_receipt_operation CHECK (CAST(operation AS BINARY) IN
        ('START','NAVIGATE_TO_ITEM','SUBMIT_ANSWER','SUBMIT_ATTEMPT','SAVE_DRAFT','DELETE_DRAFT',
         'SUBMIT_SECTION','CONTINUE_SECTION','REQUEST_HINT'));

ALTER TABLE attempt_trace_event DROP CHECK chk_trace_event_type,
    ADD CONSTRAINT chk_trace_event_type CHECK (CAST(event_type AS BINARY) IN
       ('ATTEMPT_STARTED','FORM_CREATED','QUESTION_DELIVERED','ANSWER_SUBMITTED','ANSWER_LOCKED',
        'ATTEMPT_SUBMITTED','AUTOMATIC_GRADE_PRODUCED','RESULT_RELEASED','DRAFT_SAVED','DRAFT_DELETED',
        'ITEM_NAVIGATED','ATTEMPT_EXPIRED','BRANCH_DECIDED','ATTEMPT_CANCELLED','HINT_REQUESTED')),
    ADD INDEX ix_attempt_hint_items (attempt_id, event_type, item_id);

-- The accepted response owns attempt/item/revision identity and its indexed lookup.
-- The bound snapshot owns the disclosure categories. No receipt cascade or historical backfill.
CREATE TABLE attempt_practice_feedback (
    response_id BINARY(16) NOT NULL PRIMARY KEY,
    schema_version SMALLINT NOT NULL,
    policy_snapshot_id BINARY(16) NOT NULL,
    scoring_contract_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scoring_contract_version INT NOT NULL,
    earned TINYINT NOT NULL,
    CONSTRAINT fk_practice_feedback_response FOREIGN KEY (response_id) REFERENCES attempt_accepted_response(id),
    CONSTRAINT fk_practice_feedback_policy FOREIGN KEY (policy_snapshot_id) REFERENCES attempt_policy_snapshot(id),
    CONSTRAINT chk_practice_feedback CHECK (schema_version = 1 AND scoring_contract_version > 0 AND earned IN (0,1))
) ENGINE=InnoDB;
