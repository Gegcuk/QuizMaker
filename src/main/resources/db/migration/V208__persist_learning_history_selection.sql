ALTER TABLE learning_session_start
    ADD COLUMN history_selection VARCHAR(14) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN history_selection_version SMALLINT NULL,
    DROP CHECK chk_learning_start_review_mode,
    ADD CONSTRAINT chk_learning_start_review_mode CHECK (
        (history_selection IS NULL AND history_selection_version IS NULL AND (
            (review_mode='DUE' AND selected_question_id IS NULL)
            OR (review_mode IN ('EARLY','PRACTICE') AND selected_question_id IS NOT NULL AND requested_size=1)))
        OR (history_selection IS NOT NULL AND history_selection IN ('INCORRECT_ONLY','UNSEEN_ONLY')
            AND history_selection_version IS NOT NULL AND history_selection_version=1
            AND review_mode='PRACTICE' AND selected_question_id IS NULL AND shuffled=FALSE));

-- The form already owns the selected questions and their order. Keep only the assessment
-- references needed to reauthorize a saved mistake, without retaining a copy of the answer.
CREATE TABLE learning_history_mistake (
    form_id BINARY(16) NOT NULL,
    position INT NOT NULL,
    attempt_id BINARY(16) NOT NULL,
    result_id BINARY(16) NOT NULL,
    response_id BINARY(16) NOT NULL,
    PRIMARY KEY (form_id, position),
    CONSTRAINT fk_learning_history_mistake_item FOREIGN KEY (form_id, position)
        REFERENCES learning_form_item(form_id, position) ON DELETE CASCADE
) ENGINE=InnoDB;
