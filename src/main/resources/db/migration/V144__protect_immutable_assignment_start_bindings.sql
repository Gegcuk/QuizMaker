-- A successful start permanently captures its published assignment version.
CREATE TRIGGER assignment_start_binding_no_update BEFORE UPDATE ON attempt_assignment_start_binding
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment start binding is immutable';

CREATE TRIGGER assignment_start_binding_no_delete BEFORE DELETE ON attempt_assignment_start_binding
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Assignment start binding is immutable';
