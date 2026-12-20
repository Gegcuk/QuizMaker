-- Old versions and personal activity notices retain their existing shapes.
ALTER TABLE assignment_drafts
    ADD COLUMN completion_activity_id BINARY(16) NULL,
    DROP CHECK chk_assignment_draft_policy,
    ADD CONSTRAINT chk_assignment_draft_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
        (BINARY preset_id = 'ASSIGNED_COMPLETION_ACTIVITY' AND formal_exam IS NULL AND scenario_settings IS NULL
         AND closes_at IS NOT NULL AND BINARY audience_kind = 'ROSTER' AND guest_access = 0) OR
        (BINARY preset_id = 'FREE_PRACTICE' AND formal_exam IS NULL AND scenario_settings IS NULL) OR
        (BINARY preset_id='ASSIGNED_SCENARIO' AND formal_exam IS NULL AND scenario_settings IS NOT NULL
         AND closes_at IS NOT NULL AND BINARY audience_kind='ROSTER' AND guest_access=0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["requireAllAnswers"],"additionalProperties":false,
           "properties":{"attemptLimit":{"type":["integer","null"],"minimum":1},"requireAllAnswers":{"type":"boolean"}}}',
           scenario_settings)) OR
        (BINARY preset_id = 'FORMAL_EXAM' AND formal_exam IS NOT NULL AND scenario_settings IS NULL AND closes_at IS NOT NULL
         AND BINARY audience_kind = 'ROSTER' AND guest_access = 0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["attemptLimit","cooldownSeconds","examTimeZone"],
          "properties":{"attemptLimit":{"type":"integer","minimum":1},"cooldownSeconds":{"type":"integer","minimum":0},
          "examTimeZone":{"type":"string","minLength":1,"maxLength":100},"release":{"type":"null"}}}', formal_exam))
    )),
    ADD CONSTRAINT ck_draft_completion_activity_reference CHECK (
        (BINARY preset_id = 'ASSIGNED_COMPLETION_ACTIVITY') = (completion_activity_id IS NOT NULL)),
    ADD CONSTRAINT fk_draft_completion_activity FOREIGN KEY (completion_activity_id)
        REFERENCES quiz_activity_publications(id);

ALTER TABLE assignment_versions
    ADD COLUMN completion_activity_id BINARY(16) NULL,
    DROP CHECK chk_assignment_version_policy,
    ADD CONSTRAINT chk_assignment_version_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
        (BINARY preset_id = 'ASSIGNED_COMPLETION_ACTIVITY' AND formal_exam IS NULL AND scenario_settings IS NULL
         AND closes_at IS NOT NULL AND BINARY audience_kind = 'ROSTER' AND guest_access = 0) OR
        (BINARY preset_id = 'FREE_PRACTICE' AND formal_exam IS NULL AND scenario_settings IS NULL) OR
        (BINARY preset_id='ASSIGNED_SCENARIO' AND formal_exam IS NULL AND scenario_settings IS NOT NULL
         AND closes_at IS NOT NULL AND BINARY audience_kind='ROSTER' AND guest_access=0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["requireAllAnswers"],"additionalProperties":false,
           "properties":{"attemptLimit":{"type":["integer","null"],"minimum":1},"requireAllAnswers":{"type":"boolean"}}}',
           scenario_settings)) OR
        (BINARY preset_id = 'FORMAL_EXAM' AND formal_exam IS NOT NULL AND scenario_settings IS NULL AND closes_at IS NOT NULL
         AND BINARY audience_kind = 'ROSTER' AND guest_access = 0
         AND JSON_SCHEMA_VALID('{"type":"object","required":["attemptLimit","cooldownSeconds","examTimeZone","release"],
          "properties":{"attemptLimit":{"type":"integer","minimum":1},"cooldownSeconds":{"type":"integer","minimum":0},
          "examTimeZone":{"type":"string","minLength":1,"maxLength":100},"release":{"type":"object",
          "required":["configurationId","publicationVersion","source","rule"]}}}', formal_exam))
    )),
    ADD CONSTRAINT ck_version_completion_activity_reference CHECK (
        (BINARY preset_id = 'ASSIGNED_COMPLETION_ACTIVITY') = (completion_activity_id IS NOT NULL)),
    ADD CONSTRAINT fk_version_completion_activity FOREIGN KEY (completion_activity_id)
        REFERENCES quiz_activity_publications(id);

CREATE TABLE attempt_assigned_activity_notice (
    id BINARY(16) NOT NULL PRIMARY KEY,
    assignment_version_id BINARY(16) NOT NULL,
    participant_id BINARY(16) NOT NULL,
    presented_at DATETIME(6) NOT NULL,
    attempt_id BINARY(16) NULL,
    start_state_version BIGINT NULL,
    UNIQUE KEY uq_assigned_activity_entrant (assignment_version_id, participant_id),
    UNIQUE KEY uq_assigned_activity_attempt (attempt_id),
    CONSTRAINT fk_assigned_activity_notice_version FOREIGN KEY (assignment_version_id)
        REFERENCES assignment_versions(id),
    CONSTRAINT fk_assigned_activity_notice_binding FOREIGN KEY (attempt_id)
        REFERENCES attempt_assignment_start_binding(attempt_id),
    CONSTRAINT fk_assigned_activity_notice_subject FOREIGN KEY (participant_id, attempt_id)
        REFERENCES attempt_participant_subject(user_id, attempt_id),
    CONSTRAINT ck_assigned_activity_start_evidence CHECK (
        (attempt_id IS NULL AND start_state_version IS NULL)
        OR (attempt_id IS NOT NULL AND start_state_version IS NOT NULL AND start_state_version > 0))
) ENGINE=InnoDB;
