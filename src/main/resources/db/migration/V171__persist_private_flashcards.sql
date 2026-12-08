CREATE TABLE flashcard_deck (
    deck_id BINARY(16) PRIMARY KEY,
    owner_id BINARY(16) NOT NULL,
    title VARCHAR(255) NOT NULL,
    version BIGINT NOT NULL,
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY uq_flashcard_deck_owner (owner_id, deck_id),
    KEY ix_flashcard_deck_listing (owner_id, archived, deck_id),
    FOREIGN KEY (owner_id) REFERENCES users(user_id)
);

CREATE TABLE flashcard (
    card_id BINARY(16) PRIMARY KEY,
    owner_id BINARY(16) NOT NULL,
    version BIGINT NOT NULL,
    UNIQUE KEY uq_flashcard_owner (owner_id, card_id),
    FOREIGN KEY (owner_id) REFERENCES users(user_id)
);

CREATE TABLE flashcard_revision (
    card_id BINARY(16) NOT NULL,
    version BIGINT NOT NULL,
    front TEXT NOT NULL,
    back TEXT NOT NULL,
    hint TEXT,
    PRIMARY KEY (card_id, version),
    FOREIGN KEY (card_id) REFERENCES flashcard(card_id)
);

CREATE TABLE flashcard_attachment (
    deck_id BINARY(16) NOT NULL,
    card_id BINARY(16) NOT NULL,
    owner_id BINARY(16) NOT NULL,
    position INT NOT NULL,
    PRIMARY KEY (deck_id, card_id),
    UNIQUE KEY uq_flashcard_attachment_position (deck_id, position),
    FOREIGN KEY (owner_id, deck_id) REFERENCES flashcard_deck(owner_id, deck_id),
    FOREIGN KEY (owner_id, card_id) REFERENCES flashcard(owner_id, card_id)
);

CREATE TABLE flashcard_command (
    owner_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    fingerprint BINARY(32) NOT NULL,
    operation VARCHAR(32) NOT NULL,
    recorded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    deck_id BINARY(16),
    deck_version BIGINT,
    card_id BINARY(16),
    card_version BIGINT,
    PRIMARY KEY (owner_id, command_id),
    FOREIGN KEY (owner_id) REFERENCES users(user_id)
);
