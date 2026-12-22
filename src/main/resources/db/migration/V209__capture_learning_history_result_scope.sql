-- NULL distinguishes a V208 mistake session from a new snapshot with no assessment results.
ALTER TABLE learning_session_start
    ADD COLUMN history_result_count INT NULL,
    ADD CONSTRAINT chk_learning_history_result_count CHECK (
        history_result_count IS NULL OR (history_selection IS NOT NULL
            AND history_selection='INCORRECT_ONLY' AND history_result_count>=0));

CREATE TABLE learning_history_result (
    form_id BINARY(16) NOT NULL,
    result_id BINARY(16) NOT NULL,
    PRIMARY KEY (form_id, result_id),
    CONSTRAINT fk_learning_history_result_form FOREIGN KEY (form_id)
        REFERENCES learning_form(id) ON DELETE CASCADE
) ENGINE=InnoDB;
