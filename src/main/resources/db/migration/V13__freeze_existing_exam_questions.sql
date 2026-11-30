-- Preserve the current version of already released papers. Earlier versions
-- were not recorded in the database.
UPDATE exam e
JOIN (
    SELECT exam_id, frozen, last_row
    FROM (
        SELECT exam.id AS exam_id,
            JSON_ARRAYAGG(
                CASE WHEN JSON_CONTAINS_PATH(j.item, 'one', '$.question') OR q.id IS NULL THEN j.item
                     ELSE JSON_SET(j.item, '$.question', JSON_OBJECT(
                         'id', q.id, 'bankId', q.bank_id, 'type', q.type, 'difficulty', q.difficulty,
                         'content', q.content, 'options', CAST(q.options AS CHAR),
                         'answer', q.answer, 'analysis', q.analysis, 'category', q.category, 'status', q.status
                     )) END
            ) OVER (PARTITION BY exam.id ORDER BY j.position
                    ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING) AS frozen,
            ROW_NUMBER() OVER (PARTITION BY exam.id ORDER BY j.position DESC) AS last_row
        FROM exam
        JOIN JSON_TABLE(exam.question_snapshot, '$[*]' COLUMNS(
            position FOR ORDINALITY, item JSON PATH '$', qid BIGINT PATH '$.questionId'
        )) j
        LEFT JOIN question q ON q.id = j.qid
        WHERE exam.status IN (1, 2)
    ) ordered
    WHERE last_row = 1
) snapshots ON snapshots.exam_id = e.id
SET e.question_snapshot = snapshots.frozen;
