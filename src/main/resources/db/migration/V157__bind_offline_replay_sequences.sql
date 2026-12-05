CREATE TABLE attempt_offline_replay_sequence (
    package_id BINARY(16) NOT NULL,
    sequence_number BIGINT NOT NULL,
    command_id BINARY(16) NOT NULL,
    PRIMARY KEY (package_id, sequence_number),
    UNIQUE KEY uq_offline_replay_command (package_id, command_id),
    CONSTRAINT fk_offline_replay_package FOREIGN KEY (package_id)
        REFERENCES attempt_offline_package(package_id) ON DELETE CASCADE,
    CONSTRAINT ck_offline_replay_sequence CHECK (sequence_number > 0 AND sequence_number < 9223372036854775807)
) ENGINE=InnoDB;
