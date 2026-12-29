-- A work item can wait for restored lifecycle evidence without taking the issuance path.
-- Do not reference the lifecycle row: it can be the evidence that is missing.
ALTER TABLE formal_exam_certificate_work ADD COLUMN blocked_attempt_id BINARY(16) NULL;
