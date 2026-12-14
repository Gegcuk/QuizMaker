-- A pre-existing custom permission with this unique name needs explicit reconciliation.
-- Neither adopt its grants nor overwrite its meaning.
INSERT INTO permissions (permission_name, description, resource, action)
VALUES ('TRANSCRIPTION_CREATE', 'Request transcription of own recordings', 'transcription', 'create');

-- One-time defaults only. Leave user assignments and custom roles untouched.
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM roles r JOIN permissions p ON p.permission_name = 'TRANSCRIPTION_CREATE'
WHERE CAST(r.role_name AS BINARY) IN
    ('ROLE_USER', 'ROLE_QUIZ_CREATOR', 'ROLE_MODERATOR', 'ROLE_ADMIN', 'ROLE_SUPER_ADMIN');
