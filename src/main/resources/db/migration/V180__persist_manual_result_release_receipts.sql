-- Actor-scoped command identity; retained alongside the exact existing result release.
CREATE TABLE attempt_manual_release_receipt (
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    result_id BINARY(16) NOT NULL,
    release_id BINARY(16) NOT NULL,
    assignment_version_id BINARY(16) NOT NULL,
    configuration_id BINARY(16) NOT NULL,
    configuration_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (actor_id, command_id),
    UNIQUE KEY uq_manual_release_result (result_id),
    UNIQUE KEY uq_manual_release_publication (release_id),
    CONSTRAINT fk_manual_release_result FOREIGN KEY (result_id) REFERENCES attempt_automatic_result(id),
    CONSTRAINT fk_manual_release_publication FOREIGN KEY (release_id) REFERENCES attempt_result_release(id),
    CONSTRAINT fk_manual_release_assignment FOREIGN KEY (assignment_version_id) REFERENCES assignment_versions(id),
    CONSTRAINT fk_manual_release_configuration FOREIGN KEY (configuration_id) REFERENCES result_release_configurations(id),
    CONSTRAINT chk_manual_release_hash CHECK (REGEXP_LIKE(configuration_hash, '^[0-9a-f]{64}$', 'c'))
) ENGINE=InnoDB;

CREATE TRIGGER manual_release_receipt_no_update BEFORE UPDATE ON attempt_manual_release_receipt
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Manual release receipt is immutable';
