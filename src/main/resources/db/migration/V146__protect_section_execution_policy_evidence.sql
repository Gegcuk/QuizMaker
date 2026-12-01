-- Published policy IDs and the original command outcomes remain immutable.
CREATE TRIGGER section_execution_policy_no_delete BEFORE DELETE ON section_execution_policies
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Section execution policy is immutable';

CREATE TRIGGER section_execution_policy_receipt_no_delete BEFORE DELETE ON section_execution_policy_receipts
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Section execution policy receipt is immutable';
