-- Existing snapshots retain the original preset and a NULL payload. Old readers reject the new preset.
ALTER TABLE assignment_drafts
    ADD COLUMN formal_exam JSON NULL,
    DROP CHECK chk_assignment_draft_policy,
    ADD CONSTRAINT chk_assignment_draft_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
        (BINARY preset_id = 'FREE_PRACTICE' AND formal_exam IS NULL) OR
        (BINARY preset_id = 'FORMAL_EXAM' AND formal_exam IS NOT NULL AND closes_at IS NOT NULL
         AND BINARY audience_kind = 'ROSTER' AND guest_access = 0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["attemptLimit","cooldownSeconds","examTimeZone"],
          "properties":{"attemptLimit":{"type":"integer","minimum":1},"cooldownSeconds":{"type":"integer","minimum":0},
          "examTimeZone":{"type":"string","minLength":1,"maxLength":100},"release":{"type":"null"}}}', formal_exam))
    ));

ALTER TABLE assignment_versions
    ADD COLUMN formal_exam JSON NULL,
    DROP CHECK chk_assignment_version_policy,
    ADD CONSTRAINT chk_assignment_version_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
        (BINARY preset_id = 'FREE_PRACTICE' AND formal_exam IS NULL) OR
        (BINARY preset_id = 'FORMAL_EXAM' AND formal_exam IS NOT NULL AND closes_at IS NOT NULL
         AND BINARY audience_kind = 'ROSTER' AND guest_access = 0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["attemptLimit","cooldownSeconds","examTimeZone","release"],
          "properties":{"attemptLimit":{"type":"integer","minimum":1},"cooldownSeconds":{"type":"integer","minimum":0},
          "examTimeZone":{"type":"string","minLength":1,"maxLength":100},"release":{"type":"object",
          "required":["configurationId","publicationVersion","source","rule"]}}}', formal_exam))
    ));

-- #1071 records the first adjustment marker inside its adjustment transaction under the same
-- assignment head lock. The existing start-binding ledger supplies the committed start fact.
CREATE TABLE assignment_attempt_policy_freezes (
    assignment_id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_version_id BINARY(16) NOT NULL,
    CONSTRAINT fk_assignment_attempt_policy_freeze_version FOREIGN KEY (assignment_id, assignment_version_id)
        REFERENCES assignment_versions (assignment_id, id)
) ENGINE=InnoDB;
