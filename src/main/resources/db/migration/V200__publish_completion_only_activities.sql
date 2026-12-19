CREATE TABLE quiz_activity_publications (
    id BINARY(16) NOT NULL PRIMARY KEY,
    quiz_id BINARY(16) NOT NULL,
    quiz_revision_id BINARY(16) NOT NULL,
    quiz_publication_version BIGINT NOT NULL,
    activity_version BIGINT NOT NULL,
    policy_version INT NOT NULL,
    notice_version INT NOT NULL,
    question_count INT NOT NULL,
    required_items JSON NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    published_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_activity_head (quiz_id, activity_version),
    UNIQUE KEY uq_activity_publish_command (quiz_id, actor_id, command_id),
    CONSTRAINT fk_activity_publication_revision FOREIGN KEY (quiz_id, quiz_revision_id)
        REFERENCES quiz_publications(quiz_id, revision_id),
    CONSTRAINT ck_activity_publication_shape CHECK (quiz_publication_version > 0 AND activity_version > 0
        AND policy_version > 0 AND notice_version > 0 AND question_count > 0
        AND JSON_TYPE(required_items) = 'ARRAY' AND JSON_LENGTH(required_items) <= question_count)
) ENGINE=InnoDB;

CREATE TABLE attempt_activity_notice (
    id BINARY(16) NOT NULL PRIMARY KEY,
    publication_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    presented_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_activity_notice_participant (publication_id, participant_id),
    CONSTRAINT fk_activity_notice_publication FOREIGN KEY (publication_id) REFERENCES quiz_activity_publications(id)
) ENGINE=InnoDB;

CREATE TABLE attempt_activity_publication_binding (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    notice_id BINARY(16) NOT NULL,
    CONSTRAINT fk_activity_launch_attempt FOREIGN KEY (attempt_id) REFERENCES attempt_ungraded_activity(attempt_id),
    CONSTRAINT fk_activity_launch_notice FOREIGN KEY (notice_id) REFERENCES attempt_activity_notice(id)
) ENGINE=InnoDB;
