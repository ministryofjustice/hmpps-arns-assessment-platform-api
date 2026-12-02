BEGIN;

SET LOCAL search_path TO "assessment-platform";

CREATE TEMPORARY TABLE link (oasys_pk TEXT, assessment_uuid UUID) ON COMMIT DROP;
\copy link FROM pstdin WITH (FORMAT csv)

WITH RECURSIVE
  linked_pair AS (
    SELECT DISTINCT a.assessment_uuid AS from_uuid, b.assessment_uuid AS to_uuid
    FROM link a
    JOIN link b USING (oasys_pk)
  ),
  -- Recently edited assessments and anything linked to them
  kept(uuid) AS (
    SELECT assessment.uuid
    FROM assessment
    WHERE assessment.created_at >= now() - make_interval(days => :'retention_days'::integer)
      OR EXISTS (
        SELECT 1
        FROM event
        WHERE event.assessment_uuid = assessment.uuid
          AND event.created_at >= now() - make_interval(days => :'retention_days'::integer)
      )
    UNION
    SELECT linked_pair.to_uuid
    FROM kept
    JOIN linked_pair ON linked_pair.from_uuid = kept.uuid
  ),
  deleted AS (
    DELETE FROM assessment
    WHERE NOT EXISTS (SELECT 1 FROM kept WHERE kept.uuid = assessment.uuid)
    RETURNING uuid
  )
SELECT count(*) AS deleted_count FROM deleted \gset

-- Linked assessments that no longer exist, for the coordinator cleanup
SELECT DISTINCT assessment_uuid
FROM link
WHERE NOT EXISTS (SELECT 1 FROM assessment WHERE assessment.uuid = link.assessment_uuid);

COMMIT;

\warn Deleted :deleted_count assessments
