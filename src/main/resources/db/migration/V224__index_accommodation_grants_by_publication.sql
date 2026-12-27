CREATE INDEX ix_accommodation_publication_grant
    ON assignment_accommodation_grant_versions (assignment_id, publication_id, grant_id);
