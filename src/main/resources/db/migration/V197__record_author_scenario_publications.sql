CREATE TABLE quiz_scenario_author_receipts (
    quiz_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    PRIMARY KEY (quiz_id, actor_id, command_id),
    UNIQUE KEY uq_author_scenario_revision (revision_id),
    CONSTRAINT fk_author_scenario_quiz_revision FOREIGN KEY (quiz_id, revision_id)
        REFERENCES quiz_revisions(quiz_id, id),
    CONSTRAINT fk_author_scenario_graph FOREIGN KEY (revision_id)
        REFERENCES quiz_scenario_graphs(quiz_revision_id)
) ENGINE=InnoDB;
