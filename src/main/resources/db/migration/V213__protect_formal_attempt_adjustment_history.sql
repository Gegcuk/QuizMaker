-- Keep the identity of each committed adjustment independently of its receipt and audit payload.
CREATE TABLE formal_attempt_adjustment_keys (
    id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_id BINARY(16) NOT NULL,
    learner_id BINARY(16) NOT NULL,
    actor_id BINARY(16) NOT NULL,
    command_id BINARY(16) NOT NULL,
    UNIQUE KEY uq_formal_adjustment_key_command (assignment_id,actor_id,command_id),
    KEY ix_formal_adjustment_key_learner (assignment_id,learner_id)
) ENGINE=InnoDB;

CREATE TRIGGER formal_attempt_adjustment_no_delete BEFORE DELETE ON formal_attempt_adjustments
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt adjustment evidence is immutable';

-- Install tracking first so an existing V212 writer can continue during backfill.
CREATE TRIGGER formal_attempt_adjustment_track_key AFTER INSERT ON formal_attempt_adjustments
FOR EACH ROW INSERT INTO formal_attempt_adjustment_keys (id,assignment_id,learner_id,actor_id,command_id)
VALUES (NEW.id,NEW.assignment_id,NEW.learner_id,NEW.actor_id,NEW.command_id);

COMMIT;
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
START TRANSACTION;
INSERT INTO formal_attempt_adjustment_keys (id,assignment_id,learner_id,actor_id,command_id)
SELECT a.id,a.assignment_id,a.learner_id,a.actor_id,a.command_id
FROM formal_attempt_adjustments a
LEFT JOIN formal_attempt_adjustment_keys k ON k.id=a.id
WHERE k.id IS NULL;
COMMIT;

CREATE TRIGGER formal_attempt_adjustment_key_no_update BEFORE UPDATE ON formal_attempt_adjustment_keys
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt adjustment command identity is immutable';
CREATE TRIGGER formal_attempt_adjustment_key_no_delete BEFORE DELETE ON formal_attempt_adjustment_keys
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt adjustment command identity is immutable';
