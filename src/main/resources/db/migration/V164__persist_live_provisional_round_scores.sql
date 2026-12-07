CREATE TABLE live_round_scores (
    response_id BINARY(16) NOT NULL PRIMARY KEY,
    algorithm_version SMALLINT UNSIGNED NOT NULL,
    configuration_version SMALLINT UNSIGNED NOT NULL,
    scoring_contract_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scoring_contract_version INT NOT NULL,
    earned_points TINYINT UNSIGNED NOT NULL,
    possible_points TINYINT UNSIGNED NOT NULL,
    full_window_us BIGINT UNSIGNED NOT NULL,
    tie_time_us BIGINT UNSIGNED NOT NULL,
    CONSTRAINT fk_live_score_response FOREIGN KEY (response_id) REFERENCES live_round_responses(id),
    CONSTRAINT ck_live_score_versions CHECK (
        algorithm_version > 0 AND configuration_version > 0 AND scoring_contract_version > 0
        AND CHAR_LENGTH(scoring_contract_id) > 0
    ),
    CONSTRAINT ck_live_score_values CHECK (
        possible_points > 0 AND earned_points <= possible_points AND full_window_us > 0
        AND tie_time_us <= full_window_us
    )
) ENGINE=InnoDB;
