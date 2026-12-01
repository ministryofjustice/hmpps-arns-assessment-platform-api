BEGIN;

CREATE TEMPORARY TABLE orphan (assessment_uuid UUID PRIMARY KEY) ON COMMIT DROP;
\copy orphan FROM pstdin WITH (FORMAT csv)

DELETE FROM coordinator.oasys_version
WHERE entity_uuid IN (SELECT assessment_uuid FROM orphan);

WITH deleted AS (
  DELETE FROM coordinator.oasys_associations
  WHERE entity_type IN ('AAP_PLAN', 'AAP_SAN')
    AND entity_uuid IN (SELECT assessment_uuid FROM orphan)
  RETURNING id
)
SELECT count(*) AS deleted_count FROM deleted \gset

COMMIT;

\warn Deleted :deleted_count coordinator associations
