-- A snapshot can predate issuance while the restored security journal still has events for the package.
CREATE TABLE attempt_offline_restored_security_scope (
    attempt_id BINARY(16) PRIMARY KEY,
    installation_id BINARY(16) NOT NULL,
    subject_id BINARY(16) NOT NULL,
    package_id BINARY(16) NOT NULL,
    UNIQUE KEY uq_offline_restored_security_package (package_id),
    CONSTRAINT fk_offline_restored_security_use FOREIGN KEY (attempt_id)
        REFERENCES attempt_offline_package_used(attempt_id) ON DELETE CASCADE
) ENGINE=InnoDB;
