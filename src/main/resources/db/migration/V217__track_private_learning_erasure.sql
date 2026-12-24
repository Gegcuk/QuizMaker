-- Durable learner fence and minimal erasure evidence survive removal of the learner's account.
CREATE TABLE learning_retention_fence (
    learner_id BINARY(16) NOT NULL PRIMARY KEY,
    graph_version BINARY(16) NOT NULL,
    work_id BINARY(16) NULL
) ENGINE=InnoDB;

CREATE TABLE learning_retention_request (
    request_id BINARY(16) NOT NULL PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    learner_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    graph_version BINARY(16) NOT NULL,
    next_step BIGINT NOT NULL DEFAULT 0,
    phase INT NOT NULL DEFAULT 0,
    removed_rows BIGINT NOT NULL DEFAULT 0,
    first_erased_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL
) ENGINE=InnoDB;

CREATE TABLE learning_retention_step (
    request_id BINARY(16) NOT NULL,
    position BIGINT NOT NULL,
    removed_rows BIGINT NOT NULL,
    first_erased_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (request_id, position),
    CONSTRAINT fk_learning_retention_step_request FOREIGN KEY (request_id)
        REFERENCES learning_retention_request(request_id)
) ENGINE=InnoDB;

CREATE TABLE learning_retention_replay (
    restore_id BINARY(16) NOT NULL,
    learner_id BINARY(16) NOT NULL,
    binding VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    phase INT NOT NULL,
    completed BOOLEAN NOT NULL,
    PRIMARY KEY (restore_id, learner_id)
) ENGINE=InnoDB;
