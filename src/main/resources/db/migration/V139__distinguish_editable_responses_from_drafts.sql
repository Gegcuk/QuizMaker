-- Historical and old-writer values remain ordinary drafts and are never finalized implicitly.
ALTER TABLE attempt_answer_draft
    ADD COLUMN response_intent VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
    DROP CHECK chk_draft_value,
    ADD CONSTRAINT chk_draft_value CHECK (
        (deleted = TRUE AND CAST(response_intent AS BINARY) = 'DRAFT' AND normalized_response IS NULL) OR
        (deleted = FALSE AND CAST(response_intent AS BINARY) IN ('DRAFT','EDITABLE','PENDING_CONFIRMATION') AND
            ((CAST(response_intent AS BINARY) = 'PENDING_CONFIRMATION' AND normalized_response IS NULL) OR
             (normalized_response IS NOT NULL AND JSON_VALID(normalized_response)
              AND JSON_TYPE(normalized_response) = 'OBJECT' AND OCTET_LENGTH(normalized_response) <= 65536))));
