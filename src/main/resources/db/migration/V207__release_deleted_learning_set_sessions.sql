-- Repair unfinished V206 sessions already made inaccessible by a set tombstone.
-- Retain forms, responses, review history and cycle state.
UPDATE learning_set deleted_set
JOIN learning_session se ON se.learner_id=deleted_set.learner_id AND se.set_id=deleted_set.id
JOIN learning_session_start st ON st.session_id=se.id
JOIN learning_form f ON f.id=st.form_id AND f.session_id=se.id
LEFT JOIN learning_cycle_session capture ON capture.session_id=se.id AND capture.released=FALSE
SET st.superseded=TRUE, capture.released=TRUE
WHERE deleted_set.deleted=TRUE AND st.reviewed_items<f.item_count
    AND (st.superseded=FALSE OR capture.session_id IS NOT NULL);
