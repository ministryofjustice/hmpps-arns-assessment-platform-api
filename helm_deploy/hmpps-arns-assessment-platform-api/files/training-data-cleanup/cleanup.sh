#!/bin/bash
set -euo pipefail

# Training only: permanently deletes assessments
if [[ "$NAMESPACE" != "hmpps-arns-assessment-platform-training" ]]; then
  echo "Refusing to run in namespace '$NAMESPACE': this job is for training only" >&2
  exit 1
fi

dir="$(dirname "$0")"

aap() {
  PGHOST="$AAP_DB_HOST" PGDATABASE="$AAP_DB_NAME" PGUSER="$AAP_DB_USER" PGPASSWORD="$AAP_DB_PASS" \
    psql -X -q -t -A -v ON_ERROR_STOP=1 "$@"
}

coordinator() {
  PGHOST="$COORDINATOR_DB_HOST" PGDATABASE="$COORDINATOR_DB_NAME" PGUSER="$COORDINATOR_DB_USER" PGPASSWORD="$COORDINATOR_DB_PASS" \
    psql -X -q -t -A -v ON_ERROR_STOP=1 "$@"
}

# Linked SAN and plan assessments share an OASys PK
links="$(coordinator -f "$dir/coordinator-links.sql")"

# Without links, half of a pair could be deleted
if [[ -z "$links" ]]; then
  echo "No OASys links found, nothing deleted"
  exit 0
fi

orphans="$(printf '%s\n' "$links" | aap -v retention_days="$RETENTION_DAYS" -f "$dir/aap-cleanup.sql")"

if [[ -n "$orphans" ]]; then
  printf '%s\n' "$orphans" | coordinator -f "$dir/coordinator-cleanup.sql"
fi
