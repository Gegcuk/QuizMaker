-- One durable inspection per privately staged revision. Old receipts have no inspection.
CREATE TABLE recording_inspections (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    revision_id BINARY(16) NOT NULL UNIQUE,
    media_format VARCHAR(8) NOT NULL,
    mime VARCHAR(32) NOT NULL,
    stage_version BIGINT NOT NULL DEFAULT 0,
    state ENUM('INSPECTING','TRACK_SELECTION_REQUIRED','READY','PROCESSING_UNAVAILABLE','INVALID_SOURCE','EXPIRED') NOT NULL,
    tracks JSON NOT NULL,
    selected_stream INT,
    ticks BIGINT,
    ticks_per_second INT,
    command_version BIGINT,
    command_stream INT,
    claim_id BINARY(16),
    claim_until DECIMAL(21,9),
    due_at DECIMAL(21,9) GENERATED ALWAYS AS (
        CASE WHEN state='INSPECTING' THEN COALESCE(claim_until, 0) END
    ) STORED,
    CONSTRAINT fk_inspection_source FOREIGN KEY (revision_id) REFERENCES recording_sources(revision_id) ON DELETE CASCADE,
    CONSTRAINT chk_inspection_state CHECK (
        stage_version >= 0 AND JSON_TYPE(tracks)='ARRAY'
        AND (selected_stream IS NULL OR selected_stream >= 0)
        AND (command_version IS NULL OR command_version BETWEEN 0 AND stage_version - 1)
        AND (command_stream IS NULL OR (command_version IS NOT NULL AND command_stream >= 0))
        AND (claim_id IS NULL) = (claim_until IS NULL)
        AND (claim_id IS NULL OR state='INSPECTING')
    ),
    CONSTRAINT chk_verified_duration CHECK (
        (state='READY' AND selected_stream IS NOT NULL AND ticks IS NOT NULL AND ticks_per_second IS NOT NULL
            AND ticks_per_second > 0 AND ticks BETWEEN 1 AND 7200 * CAST(ticks_per_second AS SIGNED))
        OR (state<>'READY' AND ticks IS NULL AND ticks_per_second IS NULL)
    ),
    INDEX ix_inspection_due (due_at, seq, revision_id)
);
