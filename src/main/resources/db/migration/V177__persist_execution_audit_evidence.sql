CREATE TABLE execution_audit_fact (
    fact_id BINARY(16) NOT NULL,
    installation_id BINARY(16) NOT NULL,
    organization_id BINARY(16) NULL,
    actor_id BINARY(16) NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id BINARY(16) NOT NULL,
    operation VARCHAR(32) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    correlation_id BINARY(16) NOT NULL,
    policy_version INT NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    retained_until DATETIME(6) NOT NULL,
    PRIMARY KEY (fact_id),
    KEY idx_execution_audit_retention (retained_until, fact_id),
    CONSTRAINT chk_execution_audit_version CHECK (policy_version > 0),
    CONSTRAINT chk_execution_audit_retention CHECK (recorded_at < retained_until)
);

CREATE TABLE execution_audit_delivery (
    fact_id BINARY(16) NOT NULL,
    installation_id BINARY(16) NOT NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    queued_at DATETIME(6) NOT NULL,
    available_at DATETIME(6) NULL,
    manual_command_id BINARY(16) NULL,
    first_failure_at DATETIME(6) NULL,
    failures INT NOT NULL DEFAULT 0,
    lease_token BINARY(16) NULL,
    PRIMARY KEY (fact_id),
    KEY idx_execution_audit_due (installation_id, available_at, fact_id),
    KEY idx_execution_audit_lag (installation_id, state, queued_at, fact_id),
    CONSTRAINT fk_execution_audit_delivery_fact FOREIGN KEY (fact_id)
        REFERENCES execution_audit_fact(fact_id) ON DELETE CASCADE,
    CONSTRAINT chk_execution_audit_delivery_state CHECK
        (state IN ('PENDING', 'EXHAUSTED', 'QUARANTINED', 'DELIVERED', 'MANUAL', 'SOURCE_EXPIRED')),
    CONSTRAINT chk_execution_audit_failures CHECK (failures >= 0),
    CONSTRAINT chk_execution_audit_ready CHECK ((state IN ('PENDING', 'MANUAL')) = (available_at IS NOT NULL)),
    CONSTRAINT chk_execution_audit_manual CHECK ((state = 'MANUAL') = (manual_command_id IS NOT NULL))
);

CREATE TABLE execution_audit_manual_export (
    command_id BINARY(16) NOT NULL,
    fact_id BINARY(16) NOT NULL,
    operator_id BINARY(16) NOT NULL,
    requested_at DATETIME(6) NOT NULL,
    delivery_outcome VARCHAR(20) NULL,
    PRIMARY KEY (command_id),
    KEY idx_execution_audit_manual_fact (fact_id),
    CONSTRAINT fk_execution_audit_manual_fact FOREIGN KEY (fact_id)
        REFERENCES execution_audit_fact(fact_id) ON DELETE CASCADE
);

CREATE TABLE execution_audit_export_incident (
    installation_id BINARY(16) NOT NULL,
    opened_at DATETIME(6) NULL,
    PRIMARY KEY (installation_id)
);
