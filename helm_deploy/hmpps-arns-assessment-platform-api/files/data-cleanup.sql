\set ON_ERROR_STOP on

BEGIN ISOLATION LEVEL READ COMMITTED;

SELECT set_config('search_path', format('%I', :'schema'), true);

CREATE TEMPORARY TABLE cleanup_candidates (uuid UUID PRIMARY KEY) ON COMMIT DROP;

INSERT INTO cleanup_candidates (uuid)
SELECT assessment.uuid
FROM assessment
WHERE assessment.created_at < CURRENT_TIMESTAMP - make_interval(days => :'retention_days'::integer)
  AND NOT EXISTS (
    SELECT 1
    FROM event
    WHERE event.assessment_uuid = assessment.uuid
      AND event.created_at >= CURRENT_TIMESTAMP - make_interval(days => :'retention_days'::integer)
  )
FOR UPDATE OF assessment SKIP LOCKED;

WITH deleted AS (
  DELETE FROM assessment
  WHERE assessment.uuid IN (SELECT uuid FROM cleanup_candidates)
    AND assessment.created_at < CURRENT_TIMESTAMP - make_interval(days => :'retention_days'::integer)
    AND NOT EXISTS (
      SELECT 1
      FROM event
      WHERE event.assessment_uuid = assessment.uuid
        AND event.created_at >= CURRENT_TIMESTAMP - make_interval(days => :'retention_days'::integer)
    )
  RETURNING assessment.uuid
)
SELECT 'deleted=' || count(*) FROM deleted;

COMMIT;