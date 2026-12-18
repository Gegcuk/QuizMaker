CREATE TABLE attempt_section_start_guard (
    user_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    PRIMARY KEY (user_id, revision_id)
) ENGINE=InnoDB;

CREATE TABLE attempt_section_allowance_scope (
    user_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    publication_version BIGINT NOT NULL,
    schema_version SMALLINT NOT NULL,
    maximum_attempts BIGINT NULL,
    cooldown_seconds BIGINT NOT NULL,
    cooldown_nanos INT NOT NULL,
    start_ids JSON NOT NULL,
    PRIMARY KEY (user_id, revision_id, publication_version),
    CONSTRAINT fk_section_allowance_guard FOREIGN KEY (user_id, revision_id)
        REFERENCES attempt_section_start_guard(user_id, revision_id),
    CONSTRAINT fk_section_allowance_publication FOREIGN KEY (revision_id)
        REFERENCES quiz_case_content_publications(quiz_revision_id),
    CONSTRAINT ck_section_allowance_scope CHECK (schema_version = 1 AND publication_version > 0
        AND (maximum_attempts IS NULL OR maximum_attempts >= 0)
        AND cooldown_seconds >= 0 AND cooldown_nanos BETWEEN 0 AND 999999999
        AND JSON_TYPE(start_ids) = 'ARRAY')
) ENGINE=InnoDB;

CREATE TABLE attempt_section_start_binding (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    start_event_id BINARY(16) NOT NULL UNIQUE,
    user_id BINARY(16) NOT NULL,
    revision_id BINARY(16) NOT NULL,
    publication_version BIGINT NOT NULL,
    schema_version SMALLINT NOT NULL,
    INDEX ix_start_binding_scope (user_id, revision_id, publication_version, attempt_id),
    CONSTRAINT fk_section_start_event FOREIGN KEY (start_event_id) REFERENCES attempt_trace_event(event_id),
    CONSTRAINT fk_section_start_lifecycle FOREIGN KEY (attempt_id) REFERENCES attempt_lifecycle_state(attempt_id),
    CONSTRAINT fk_section_start_scope FOREIGN KEY (user_id, revision_id, publication_version)
        REFERENCES attempt_section_allowance_scope(user_id, revision_id, publication_version),
    CONSTRAINT ck_section_start_binding CHECK (schema_version = 1 AND publication_version > 0)
) ENGINE=InnoDB;
