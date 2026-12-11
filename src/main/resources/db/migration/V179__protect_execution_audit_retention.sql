DELIMITER $$

CREATE TRIGGER execution_audit_fact_retain BEFORE DELETE ON execution_audit_fact
FOR EACH ROW
BEGIN
    DECLARE caller_zone VARCHAR(64);
    DECLARE database_now DATETIME(6);

    -- The cutoff is UTC. Sample server wall time without inheriting the caller's zone or statement clock.
    SET caller_zone = @@session.time_zone;
    SET SESSION time_zone = '+00:00';
    SET database_now = SYSDATE(6);
    SET SESSION time_zone = caller_zone;

    IF database_now < OLD.retained_until THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Execution audit fact is still retained';
    END IF;
END$$

DELIMITER ;
