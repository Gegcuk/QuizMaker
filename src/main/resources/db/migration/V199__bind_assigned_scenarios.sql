-- Existing assignment versions and start bindings keep their original classification.
ALTER TABLE assignment_drafts
    ADD COLUMN scenario_settings JSON NULL,
    DROP CHECK chk_assignment_draft_content,
    ADD CONSTRAINT chk_assignment_draft_content CHECK (
        (content_schema_version=4 AND BINARY preset_id='ASSIGNED_SCENARIO') OR
        (content_schema_version=1 AND BINARY preset_id<>'ASSIGNED_SCENARIO')),
    DROP CHECK chk_assignment_draft_policy,
    ADD CONSTRAINT chk_assignment_draft_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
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
    ));

ALTER TABLE assignment_versions
    ADD COLUMN scenario_settings JSON NULL,
    DROP CHECK chk_assignment_version_content,
    ADD CONSTRAINT chk_assignment_version_content CHECK (
        (content_schema_version=4 AND BINARY preset_id='ASSIGNED_SCENARIO') OR
        (content_schema_version=1 AND BINARY preset_id<>'ASSIGNED_SCENARIO')),
    DROP CHECK chk_assignment_version_policy,
    ADD CONSTRAINT chk_assignment_version_policy CHECK (policy_schema_version = 1 AND preset_version = 1 AND (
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
    ));

ALTER TABLE attempt_assignment_start_binding
    ADD COLUMN scenario_participant_id BINARY(16) NULL,
    ADD INDEX ix_scenario_assignment_participant (assignment_id, scenario_participant_id),
    ADD CONSTRAINT fk_scenario_start_authenticated_subject FOREIGN KEY (scenario_participant_id, attempt_id)
        REFERENCES attempt_participant_subject(user_id, attempt_id),
    ADD CONSTRAINT chk_assignment_start_participant_kind CHECK (
        formal_participant_id IS NULL OR scenario_participant_id IS NULL);
