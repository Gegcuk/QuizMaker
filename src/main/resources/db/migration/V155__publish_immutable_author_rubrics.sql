-- Authoring evidence is independent of mutable user and quiz rows and of executable scoring bindings.
CREATE TABLE author_rubric_drafts (
    quiz_id BINARY(16) NOT NULL,
    question_id BINARY(16) NOT NULL,
    draft_version BIGINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    author_id BINARY(16) NOT NULL,
    source_quiz_revision_id BINARY(16) NOT NULL,
    source_question_revision_id BINARY(16) NOT NULL,
    scoring_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scoring_version INT NOT NULL,
    canonical_rubric MEDIUMTEXT CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rubric_hash BINARY(32) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (quiz_id, question_id, draft_version),
    UNIQUE KEY uq_author_rubric_draft_command (quiz_id, question_id, command_id),
    CONSTRAINT fk_author_rubric_source_quiz FOREIGN KEY (source_quiz_revision_id) REFERENCES quiz_revisions(id),
    CONSTRAINT fk_author_rubric_source_question FOREIGN KEY (source_question_revision_id) REFERENCES question_revisions(id),
    CONSTRAINT ck_author_rubric_draft_version CHECK (draft_version > 0 AND scoring_version > 0)
) ENGINE=InnoDB;

CREATE TABLE author_rubric_publications (
    id BINARY(16) NOT NULL PRIMARY KEY,
    quiz_id BINARY(16) NOT NULL,
    question_id BINARY(16) NOT NULL,
    draft_version BIGINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    author_id BINARY(16) NOT NULL,
    question_revision_id BINARY(16) NOT NULL,
    published_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_author_rubric_publish_draft (quiz_id, question_id, draft_version),
    UNIQUE KEY uq_author_rubric_publish_command (quiz_id, question_id, command_id),
    UNIQUE KEY uq_author_rubric_published_question (question_revision_id),
    CONSTRAINT fk_author_rubric_draft FOREIGN KEY (quiz_id, question_id, draft_version)
        REFERENCES author_rubric_drafts(quiz_id, question_id, draft_version),
    CONSTRAINT fk_author_rubric_question FOREIGN KEY (question_revision_id) REFERENCES question_revisions(id)
) ENGINE=InnoDB;
