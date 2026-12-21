ALTER TABLE questions
    ADD COLUMN difficulty_scale_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN difficulty_grade TINYINT UNSIGNED NULL,
    ADD CONSTRAINT chk_questions_difficulty_level CHECK (
        (difficulty_scale_version IS NULL AND difficulty_grade IS NULL)
        OR (difficulty_scale_version IS NOT NULL
            AND CAST(difficulty_scale_version AS BINARY) = CAST('difficulty-scale/v1' AS BINARY)
            AND difficulty_grade IS NOT NULL AND difficulty_grade BETWEEN 1 AND 5
            AND difficulty = CASE WHEN difficulty_grade <= 2 THEN 'EASY'
                                  WHEN difficulty_grade = 3 THEN 'MEDIUM' ELSE 'HARD' END)
    );

ALTER TABLE question_revisions
    ADD COLUMN difficulty_scale_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN difficulty_grade TINYINT UNSIGNED NULL,
    ADD CONSTRAINT chk_question_revisions_difficulty_level CHECK (
        (difficulty_scale_version IS NULL AND difficulty_grade IS NULL)
        OR (difficulty_scale_version IS NOT NULL
            AND CAST(difficulty_scale_version AS BINARY) = CAST('difficulty-scale/v1' AS BINARY)
            AND difficulty_grade IS NOT NULL AND difficulty_grade BETWEEN 1 AND 5
            AND difficulty = CASE WHEN difficulty_grade <= 2 THEN 'EASY'
                                  WHEN difficulty_grade = 3 THEN 'MEDIUM' ELSE 'HARD' END)
    );

DELIMITER $$
-- The existing routine continues to serve legacy candidates and older writers.
CREATE PROCEDURE scenario_insert_questions_with_difficulty(IN scenario_id BINARY(16), IN candidates JSON)
MODIFIES SQL DATA
BEGIN
    DECLARE candidate_index INT DEFAULT 0;
    DECLARE candidate JSON;
    DECLARE inserted_ids JSON DEFAULT (JSON_ARRAY());
    DECLARE inserted BOOLEAN;
    DECLARE CONTINUE HANDLER FOR 1062 SET inserted=FALSE;

    WHILE candidate_index<JSON_LENGTH(candidates) DO
        SET candidate=JSON_EXTRACT(candidates, CONCAT('$[',candidate_index,']')), inserted=TRUE;
        INSERT INTO question_revisions (id,question_id,schema_version,question_type,difficulty,
            question_text,content,hint,explanation,attachment_url,attachment_asset_id,created_at,
            creating_scenario_revision_id,difficulty_scale_version,difficulty_grade)
        SELECT UNHEX(revision_hex),UNHEX(source_hex),format_version,kind,difficulty_name,prompt,payload,
            hint_text,explanation_text,asset_url,UNHEX(asset_hex),created,scenario_id,scale_version,grade
        FROM JSON_TABLE(candidate, '$' COLUMNS (
            revision_hex CHAR(32) PATH '$[0]', source_hex CHAR(32) PATH '$[1]', format_version SMALLINT PATH '$[2]',
            kind VARCHAR(50) PATH '$[3]', difficulty_name VARCHAR(20) PATH '$[4]', prompt VARCHAR(1000) PATH '$[5]',
            payload LONGTEXT PATH '$[6]', hint_text VARCHAR(500) PATH '$[7]', explanation_text VARCHAR(2000) PATH '$[8]',
            asset_url VARCHAR(2048) PATH '$[9]', asset_hex CHAR(32) PATH '$[10]', created DATETIME(6) PATH '$[11]',
            scale_version VARCHAR(32) PATH '$[12]', grade TINYINT UNSIGNED PATH '$[13]'
        )) AS fields;
        IF inserted THEN
            SET inserted_ids=JSON_ARRAY_APPEND(inserted_ids,'$',JSON_UNQUOTE(JSON_EXTRACT(candidate,'$[0]')));
        END IF;
        SET candidate_index=candidate_index+1;
    END WHILE;
    SELECT UNHEX(id_hex) AS id FROM JSON_TABLE(inserted_ids, '$[*]' COLUMNS (id_hex CHAR(32) PATH '$')) AS written;
END$$
DELIMITER ;
