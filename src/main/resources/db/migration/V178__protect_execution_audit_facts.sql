DELIMITER $$

CREATE TRIGGER execution_audit_fact_no_change BEFORE UPDATE ON execution_audit_fact
FOR EACH ROW
BEGIN
    -- The published writer uses a no-op update on duplicate identity before checking exact replay.
    IF NOT (
        (NEW.fact_id <=> OLD.fact_id)
        AND (NEW.installation_id <=> OLD.installation_id)
        AND (NEW.organization_id <=> OLD.organization_id)
        AND (NEW.actor_id <=> OLD.actor_id)
        AND (CAST(NEW.purpose AS BINARY) <=> CAST(OLD.purpose AS BINARY))
        AND (CAST(NEW.resource_type AS BINARY) <=> CAST(OLD.resource_type AS BINARY))
        AND (NEW.resource_id <=> OLD.resource_id)
        AND (CAST(NEW.operation AS BINARY) <=> CAST(OLD.operation AS BINARY))
        AND (CAST(NEW.outcome AS BINARY) <=> CAST(OLD.outcome AS BINARY))
        AND (NEW.correlation_id <=> OLD.correlation_id)
        AND (NEW.policy_version <=> OLD.policy_version)
        AND (NEW.recorded_at <=> OLD.recorded_at)
        AND (NEW.retained_until <=> OLD.retained_until)
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Execution audit facts are immutable';
    END IF;
END$$

DELIMITER ;
