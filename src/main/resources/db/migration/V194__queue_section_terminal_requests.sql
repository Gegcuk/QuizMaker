-- Rebuildable work only. The immutable section step owns the deadline and command.
CREATE TABLE attempt_section_terminal_work (
    attempt_id BINARY(16) NOT NULL PRIMARY KEY,
    command_id BINARY(16) NOT NULL,
    effective_deadline DATETIME(6) NOT NULL,
    KEY ix_section_terminal_due (effective_deadline, attempt_id),
    CONSTRAINT fk_section_terminal_step FOREIGN KEY (command_id)
        REFERENCES attempt_section_step (command_id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- Capture newly journaled work even while an older application writer is still running.
CREATE TRIGGER section_step_queue_terminal AFTER INSERT ON attempt_section_step
FOR EACH ROW
INSERT INTO attempt_section_terminal_work (attempt_id, command_id, effective_deadline)
SELECT NEW.attempt_id, NEW.command_id, NEW.effective_at
WHERE NEW.phase = 'TERMINAL_REQUIRED';

INSERT INTO attempt_section_terminal_work (attempt_id, command_id, effective_deadline)
SELECT j.attempt_id, j.command_id, j.effective_at
FROM attempt_section_step j
JOIN attempt_lifecycle_state l ON l.attempt_id = j.attempt_id
WHERE j.phase = 'TERMINAL_REQUIRED' AND l.execution_state = 'IN_PROGRESS'
ON DUPLICATE KEY UPDATE effective_deadline = attempt_section_terminal_work.effective_deadline;
