DELIMITER $$
-- Preserve V134 and V205 for older writers. The new batch also reports metadata
-- on a duplicate that committed after the caller's repeatable-read snapshot.
CREATE PROCEDURE scenario_insert_questions_with_topics(IN scenario_id BINARY(16), IN candidates JSON)
MODIFIES SQL DATA
BEGIN
    DECLARE candidate_index INT DEFAULT 0;
    DECLARE candidate JSON;
    DECLARE outcomes JSON DEFAULT (JSON_ARRAY());
    DECLARE inserted BOOLEAN;
    DECLARE CONTINUE HANDLER FOR 1062 SET inserted=FALSE;

    WHILE candidate_index<JSON_LENGTH(candidates) DO
        SET candidate=JSON_EXTRACT(candidates, CONCAT('$[',candidate_index,']')), inserted=TRUE;
        INSERT INTO question_revisions (id,question_id,schema_version,question_type,difficulty,
            question_text,content,hint,explanation,attachment_url,attachment_asset_id,created_at,
            creating_scenario_revision_id,difficulty_scale_version,difficulty_grade,topic_ids_v1)
        SELECT UNHEX(revision_hex),UNHEX(source_hex),format_version,kind,difficulty_name,prompt,payload,
            hint_text,explanation_text,asset_url,UNHEX(asset_hex),created,scenario_id,scale_version,grade,topics
        FROM JSON_TABLE(candidate, '$' COLUMNS (
            revision_hex CHAR(32) PATH '$[0]', source_hex CHAR(32) PATH '$[1]', format_version SMALLINT PATH '$[2]',
            kind VARCHAR(50) PATH '$[3]', difficulty_name VARCHAR(20) PATH '$[4]', prompt VARCHAR(1000) PATH '$[5]',
            payload LONGTEXT PATH '$[6]', hint_text VARCHAR(500) PATH '$[7]', explanation_text VARCHAR(2000) PATH '$[8]',
            asset_url VARCHAR(2048) PATH '$[9]', asset_hex CHAR(32) PATH '$[10]', created DATETIME(6) PATH '$[11]',
            scale_version VARCHAR(32) PATH '$[12]', grade TINYINT UNSIGNED PATH '$[13]',
            topics VARCHAR(2048) PATH '$[14]' ERROR ON ERROR
        )) AS fields;
        SET outcomes=JSON_ARRAY_APPEND(outcomes,'$',JSON_ARRAY(JSON_UNQUOTE(JSON_EXTRACT(candidate,'$[0]')),inserted));
        SET candidate_index=candidate_index+1;
    END WHILE;
    SELECT q.id, b.was_inserted, (q.topic_ids_v1 IS NOT NULL OR q.difficulty_grade IS NOT NULL) AS has_metadata
    FROM JSON_TABLE(outcomes, '$[*]' COLUMNS (
        id_hex CHAR(32) PATH '$[0]', was_inserted BOOLEAN PATH '$[1]'
    )) AS b STRAIGHT_JOIN question_revisions q ON q.id=UNHEX(b.id_hex)
    FOR SHARE OF q;
END$$
DELIMITER ;
