ALTER TABLE question_revisions
    DROP CHECK chk_question_revision_version,
    ADD CONSTRAINT chk_question_revision_version CHECK (schema_version = 1 OR
        (schema_version = 2 AND CAST(question_type AS BINARY) = 'MCQ_SINGLE'
          AND hint IS NULL AND explanation IS NULL AND attachment_url IS NULL AND attachment_asset_id IS NULL));

ALTER TABLE quiz_scenario_graphs
    DROP CHECK chk_scenario_graph_shape,
    ADD CONSTRAINT chk_scenario_graph_shape CHECK (schema_version IN (1, 2)
        AND item_count >= 0 AND node_count > 0 AND edge_count >= 0);

ALTER TABLE attempt_branch_decision ADD COLUMN earlier_answer_count INT NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_branch_earlier_answer_count CHECK (earlier_answer_count BETWEEN 0 AND 767);

CREATE TABLE attempt_branch_decision_answer (
    form_id BINARY(16) NOT NULL,
    decision_id BINARY(16) NOT NULL,
    accepted_response_id BINARY(16) NOT NULL,
    PRIMARY KEY (form_id, decision_id, accepted_response_id),
    CONSTRAINT fk_branch_extra_answer_decision FOREIGN KEY (form_id, decision_id)
        REFERENCES attempt_branch_decision(form_id, decision_id),
    CONSTRAINT fk_branch_extra_answer_fact FOREIGN KEY (accepted_response_id)
        REFERENCES attempt_accepted_response(id)
) ENGINE=InnoDB;

CREATE TRIGGER branch_decision_answer_no_update BEFORE UPDATE ON attempt_branch_decision_answer
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Immutable branch evidence';
