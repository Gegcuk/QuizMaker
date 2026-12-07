ALTER TABLE live_memberships ADD UNIQUE KEY uq_live_membership_session_id (session_id, id);

CREATE TABLE live_round_responses (
    id BINARY(16) NOT NULL PRIMARY KEY,
    session_id BINARY(16) NOT NULL,
    membership_id BINARY(16) NOT NULL,
    round_number INT NOT NULL,
    round_version BIGINT NOT NULL,
    item_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    command_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    question_revision_id BINARY(16) NOT NULL,
    binding_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_at DATETIME(6) NOT NULL,
    normalized_response JSON NOT NULL,
    UNIQUE KEY uq_live_response_round (session_id, membership_id, round_number),
    UNIQUE KEY uq_live_response_command (session_id, membership_id, command_id),
    CONSTRAINT fk_live_response_membership FOREIGN KEY (session_id, membership_id)
        REFERENCES live_memberships(session_id, id),
    CONSTRAINT fk_live_response_round FOREIGN KEY (session_id, round_version)
        REFERENCES live_round_transitions(session_id, state_version),
    CONSTRAINT fk_live_response_binding FOREIGN KEY (question_revision_id)
        REFERENCES question_revision_contract_bindings(question_revision_id),
    CONSTRAINT ck_live_response_shape CHECK (round_number>=1 AND round_version>=2
        AND JSON_TYPE(normalized_response)='OBJECT')
) ENGINE=InnoDB;
