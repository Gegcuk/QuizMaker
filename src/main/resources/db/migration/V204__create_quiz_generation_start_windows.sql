CREATE TABLE quiz_generation_start_windows (
    user_id BINARY(16) NOT NULL,
    window_started_at DATETIME(6) NOT NULL,
    accepted_count TINYINT UNSIGNED NOT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT fk_quiz_generation_start_windows_user
        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE,
    CONSTRAINT chk_quiz_generation_start_windows_count CHECK (accepted_count <= 3)
) ENGINE=InnoDB;
