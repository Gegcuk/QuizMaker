CREATE TABLE assignment_capacity_state (
    assignment_id BINARY(16) NOT NULL PRIMARY KEY,
    occupied BIGINT NULL,
    FOREIGN KEY (assignment_id) REFERENCES assignment_publication_heads(assignment_id),
    CHECK (occupied >= 0)
) ENGINE=InnoDB;

-- A legacy publication could introduce a capacity after unlimited starts.
-- A NULL count quarantines only the assignment with unclassifiable start evidence.
INSERT INTO assignment_capacity_state(assignment_id, occupied)
SELECT h.assignment_id,
       CASE WHEN EXISTS (
           SELECT 1 FROM attempt_assignment_start_binding b
           JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
           LEFT JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
           WHERE b.assignment_id=h.assignment_id
             AND (s.user_id IS NULL OR s.schema_version<>1 OR s.subject_type<>'AUTHENTICATED_USER'
                  OR (v.preset_id='FORMAL_EXAM' AND NOT (b.formal_participant_id <=> s.user_id)))
       ) THEN NULL ELSE 0 END
FROM assignment_publication_heads h
JOIN assignment_versions current_version ON current_version.id=h.publication_id
    AND current_version.assignment_id=h.assignment_id
WHERE current_version.capacity_limit IS NOT NULL;

CREATE TABLE assignment_capacity_seat (
    assignment_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    overage_attempt_id BINARY(16) NULL,
    PRIMARY KEY (assignment_id, participant_id),
    FOREIGN KEY (assignment_id) REFERENCES assignment_capacity_state(assignment_id),
    FOREIGN KEY (overage_attempt_id) REFERENCES attempt_assignment_start_binding(attempt_id)
) ENGINE=InnoDB;

INSERT INTO assignment_capacity_seat(assignment_id, participant_id)
SELECT DISTINCT b.assignment_id, s.user_id
FROM assignment_capacity_state c
JOIN attempt_assignment_start_binding b ON b.assignment_id=c.assignment_id
JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
WHERE c.occupied IS NOT NULL;

UPDATE assignment_capacity_state c
JOIN (SELECT assignment_id, COUNT(*) AS occupied FROM assignment_capacity_seat GROUP BY assignment_id) census
  ON census.assignment_id=c.assignment_id
SET c.occupied=census.occupied;
