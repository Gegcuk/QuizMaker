-- Older CLAIMED rows could already have reached the provider. Only a new reservation is safe to resume.
ALTER TABLE result_notice_mail_attempt
    ADD COLUMN event_id BINARY(16) NULL,
    ADD COLUMN source_version BIGINT NULL,
    ADD COLUMN handoff_at DATETIME(6) NULL;

-- An unresolved delivery still references its original event. Completed attempts can refer to
-- an earlier event after consolidation, so leave their unavailable identity fields unset.
UPDATE result_notice_mail_attempt a
JOIN result_notice_mail m ON m.claim_id=a.claim_id
SET a.event_id=m.event_id,a.source_version=m.source_version,
    a.outcome=CASE WHEN m.state='CLAIMED' THEN 'UNKNOWN' ELSE a.outcome END
WHERE m.state IN ('CLAIMED','UNKNOWN');

UPDATE result_notice_mail SET state='UNKNOWN' WHERE state='CLAIMED';
