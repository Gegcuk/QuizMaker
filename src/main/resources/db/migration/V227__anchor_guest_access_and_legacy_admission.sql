-- Bring earlier V226 rows forward without renewing any rotated grant.
UPDATE guest_access_capabilities AS root
JOIN (
    SELECT root_id, MIN(first_used_at) AS first_use
    FROM guest_access_capabilities
    WHERE first_used_at IS NOT NULL
    GROUP BY root_id
) AS history ON history.root_id = root.id
SET root.first_used_at = history.first_use
WHERE root.id = root.root_id
  AND (root.first_used_at IS NULL OR root.first_used_at > history.first_use);

-- Legacy entry authority comes from the existing link, checked by the trusted adapter.
-- Preserve mapping identity, expiry, consumption, withdrawal and all exchange receipts.
ALTER TABLE guest_entry_capabilities MODIFY fingerprint BINARY(32) NULL;

UPDATE guest_entry_capabilities SET fingerprint = NULL WHERE legacy_link_id IS NOT NULL;

ALTER TABLE guest_entry_capabilities
    ADD CONSTRAINT chk_guest_entry_bearer_source
        CHECK ((legacy_link_id IS NULL) = (fingerprint IS NOT NULL));
