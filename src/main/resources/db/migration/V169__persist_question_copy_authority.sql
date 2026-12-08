CREATE TABLE question_copy_grants (
    quiz_id BINARY(16) NOT NULL,
    question_id BINARY(16) NOT NULL,
    recipient_id BINARY(16) NOT NULL,
    owner_id BINARY(16) NOT NULL,
    active BOOLEAN NOT NULL,
    PRIMARY KEY (quiz_id, question_id, recipient_id)
) ENGINE=InnoDB;

CREATE TABLE question_copy_commands (
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    quiz_id BINARY(16) NOT NULL,
    question_id BINARY(16) NOT NULL,
    recipient_id BINARY(16) NOT NULL,
    operation VARCHAR(8) NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    copy_id BINARY(16) NULL,
    source_revision_id BINARY(16) NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (actor_id, command_id),
    UNIQUE KEY uk_question_copy_id (copy_id),
    CONSTRAINT chk_question_copy_receipt CHECK (
        operation IN ('GRANT', 'REVOKE', 'COPY')
        AND ((operation = 'COPY' AND completed AND copy_id IS NOT NULL AND source_revision_id IS NOT NULL)
             OR ((operation <> 'COPY' OR NOT completed) AND copy_id IS NULL AND source_revision_id IS NULL))
    )
) ENGINE=InnoDB;
