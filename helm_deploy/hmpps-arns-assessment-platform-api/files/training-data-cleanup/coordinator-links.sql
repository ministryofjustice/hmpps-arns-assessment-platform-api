COPY (
  SELECT oasys_assessment_pk, entity_uuid
  FROM coordinator.oasys_associations
  WHERE entity_type IN ('AAP_PLAN', 'AAP_SAN')
) TO STDOUT WITH (FORMAT csv);
