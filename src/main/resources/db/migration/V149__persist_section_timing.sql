-- A timed section owns one deadline and one expiry identity. Retired timers are history.
CREATE TABLE attempt_section_timing (
    attempt_id BINARY(16) NOT NULL,
    form_id BINARY(16) NOT NULL,
    section_id BINARY(16) NOT NULL,
    timing_version INT NOT NULL,
    event_id BINARY(16) NOT NULL,
    eligible_at DATETIME(6) NOT NULL,
    break_ends_at DATETIME(6) NULL,
    starts_at DATETIME(6) NOT NULL,
    deadline DATETIME(6) NOT NULL,
    is_open BOOLEAN NOT NULL DEFAULT TRUE,
    open_attempt_id BINARY(16) GENERATED ALWAYS AS (IF(is_open, attempt_id, NULL)) STORED,
    PRIMARY KEY (attempt_id, section_id),
    UNIQUE KEY uq_section_timing_event (event_id),
    UNIQUE KEY uq_section_timing_open (open_attempt_id),
    KEY ix_section_timing_due (is_open, deadline, attempt_id),
    CONSTRAINT fk_section_timing_binding FOREIGN KEY (attempt_id, form_id)
        REFERENCES attempt_trace_stream(attempt_id, form_id),
    CONSTRAINT fk_section_timing_form FOREIGN KEY (form_id, section_id)
        REFERENCES attempt_form_section(form_id, section_id),
    CONSTRAINT chk_section_timing_dates CHECK (timing_version > 0 AND is_open IN (FALSE, TRUE)
        AND deadline > starts_at AND starts_at >= eligible_at
        AND ((break_ends_at IS NULL AND starts_at = eligible_at)
            OR (break_ends_at > eligible_at AND starts_at <= break_ends_at)))
) ENGINE=InnoDB;
