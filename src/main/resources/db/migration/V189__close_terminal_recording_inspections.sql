-- Preserve existing ordinals. CLOSED retains the original media declaration for
-- command replay without making a cancelled or processed upload due for inspection.
-- MySQL 8.4 may rebuild this table because the stored due_at depends on state.
-- Pause inspection writers for the migration and allow space for a table copy.
ALTER TABLE recording_inspections
    MODIFY state ENUM('INSPECTING','TRACK_SELECTION_REQUIRED','READY','PROCESSING_UNAVAILABLE',
                      'INVALID_SOURCE','EXPIRED','CLOSED') NOT NULL;
