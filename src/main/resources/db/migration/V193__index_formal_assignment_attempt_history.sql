-- The immutable assignment binding remains the authoritative start fact. Existing practice
-- bindings keep NULL. V192 did not admit any formal starts. An unclassified binding blocks
-- formal admission rather than being backfilled from a mutable quiz or a command receipt.
ALTER TABLE attempt_assignment_start_binding
    ADD COLUMN formal_participant_id BINARY(16) NULL,
    ADD INDEX ix_formal_assignment_participant (assignment_id, formal_participant_id),
    ADD CONSTRAINT fk_formal_start_authenticated_subject FOREIGN KEY (formal_participant_id, attempt_id)
        REFERENCES attempt_participant_subject(user_id, attempt_id);

-- Lock the one learner's history before evaluating a new start. There is no mutable counter
-- and no dependence on receipt retention. Adjustments must use this same guard for the learner.
CREATE TABLE attempt_formal_assignment_allowance_guard (
    assignment_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    PRIMARY KEY (assignment_id, participant_id),
    CONSTRAINT fk_formal_allowance_assignment FOREIGN KEY (assignment_id)
        REFERENCES assignment_publication_heads(assignment_id)
) ENGINE=InnoDB;
