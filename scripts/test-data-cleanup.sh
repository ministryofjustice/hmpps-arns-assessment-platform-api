#!/usr/bin/env bash
set -euo pipefail

root_dir="$(cd "$(dirname "$0")/.." && pwd)"
sql_file="$root_dir/helm_deploy/hmpps-arns-assessment-platform-api/files/data-cleanup.sql"
migrations_dir="$root_dir/src/main/resources/db/migration"
container_name="data-cleanup-test-$$"
test_dir="$(mktemp -d)"

cleanup() {
  docker rm -f "$container_name" >/dev/null 2>&1 || true
  rm -rf "$test_dir"
}
trap cleanup EXIT

psql_container() {
  docker exec -i "$container_name" psql -X -qAt -U postgres -v ON_ERROR_STOP=1 "$@"
}

assert_equals() {
  if [[ "$1" != "$2" ]]; then
    printf 'Expected %s, got %s\n' "$2" "$1" >&2
    exit 1
  fi
}

docker run -d --name "$container_name" --network none \
  -e POSTGRES_PASSWORD=cleanup-test-password \
  -e 'POSTGRES_INITDB_ARGS=--auth-host=scram-sha-256 --auth-local=trust' \
  -v "$migrations_dir:/migrations:ro" -v "$sql_file:/cleanup.sql:ro" \
  postgres:18 >/dev/null

deadline=$((SECONDS + 60))
until docker exec "$container_name" pg_isready -h 127.0.0.1 -U postgres >/dev/null 2>&1; do
  if (( SECONDS >= deadline )); then
    echo 'PostgreSQL did not become ready' >&2
    exit 1
  fi
done

psql_container -c 'CREATE SCHEMA "assessment-platform"' >/dev/null
for version in {1..11}; do
  migration=("$migrations_dir"/V"$version"__*.sql)
  psql_container -c 'SET search_path TO "assessment-platform"' \
    -f "/migrations/$(basename "${migration[0]}")" >/dev/null
done

result=$(psql_container -v schema=assessment-platform -v retention_days=30 -f - -f /cleanup.sql <<'SQL'
BEGIN;
SET search_path TO "assessment-platform";
INSERT INTO user_details (uuid, user_id, display_name, auth_source)
VALUES (md5('user')::uuid, 'test', 'Test', 'test');
INSERT INTO assessment (uuid, created_at, type)
SELECT md5(number::text)::uuid,
       CURRENT_TIMESTAMP - make_interval(days => CASE WHEN number = 3 THEN 1 WHEN number = 6 THEN 30 ELSE 40 END),
       'TEST'
FROM generate_series(1, 8) AS number;
INSERT INTO event (uuid, created_at, data, assessment_uuid, user_details_uuid, position, deleted)
SELECT md5(('event' || number)::text)::uuid,
       CURRENT_TIMESTAMP - make_interval(days => CASE WHEN number = 1 THEN 40 WHEN number = 5 THEN 30 ELSE 1 END),
       '{"type":"Test"}'::jsonb, md5(number::text)::uuid, md5('user')::uuid, 0, number = 7
FROM (VALUES (1), (2), (5), (7)) AS events(number);
INSERT INTO assessment_identifier (uuid, created_at, identifier_type, identifier, assessment_uuid)
VALUES (md5('identifier')::uuid, CURRENT_TIMESTAMP, 'TEST', 'test', md5('1')::uuid);
INSERT INTO aggregate (uuid, updated_at, events_from, events_to, events_applied, data, assessment_uuid, version, position)
VALUES (md5('aggregate')::uuid, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, '{"type":"Test"}', md5('1')::uuid, 0, 0);
INSERT INTO timeline (uuid, created_at, event_type, data, user_details_uuid, assessment_uuid, position)
VALUES (md5('timeline1')::uuid, CURRENT_TIMESTAMP, 'TEST', '{}', md5('user')::uuid, md5('1')::uuid, 0),
       (md5('timeline8')::uuid, CURRENT_TIMESTAMP, 'TEST', '{}', md5('user')::uuid, md5('8')::uuid, 0);
SQL
)
assert_equals "$(printf '%s\n' "$result" | tail -n 1)" 'deleted=3'
assert_equals "$(psql_container -c 'SELECT count(*) FROM "assessment-platform".assessment')" 5
assert_equals "$(psql_container -c 'SELECT count(*) FROM "assessment-platform".assessment WHERE uuid IN (md5('\''2'\'')::uuid, md5('\''3'\'')::uuid, md5('\''5'\'')::uuid, md5('\''6'\'')::uuid, md5('\''7'\'')::uuid)')" 5
for table in assessment_identifier aggregate timeline; do
  assert_equals "$(psql_container -c "SELECT count(*) FROM \"assessment-platform\".$table")" 0
done
assert_equals "$(psql_container -c 'SELECT count(*) FROM "assessment-platform".user_details')" 1
psql_container -c 'UPDATE "assessment-platform".assessment SET created_at = now() WHERE uuid = md5('\''6'\'')::uuid; UPDATE "assessment-platform".event SET created_at = now() WHERE assessment_uuid = md5('\''5'\'')::uuid' >/dev/null

result=$(docker run --rm --network "container:$container_name" --user 999 --read-only \
  -e PGHOST=127.0.0.1 -e PGUSER=postgres -e PGDATABASE=postgres -e PGPASSWORD=cleanup-test-password \
  -v "$sql_file:/cleanup/data-cleanup.sql:ro" postgres:18 \
  psql -X -qAt -v ON_ERROR_STOP=1 -v schema=assessment-platform -v retention_days=30 \
  -f /cleanup/data-cleanup.sql)
assert_equals "$(printf '%s\n' "$result" | tail -n 1)" 'deleted=0'
if docker run --rm --network "container:$container_name" --user 999 --read-only \
  -e PGHOST=127.0.0.1 -e PGUSER=postgres -e PGDATABASE=postgres -e PGPASSWORD=incorrect \
  -v "$sql_file:/cleanup/data-cleanup.sql:ro" postgres:18 \
  psql -X -qAt -v ON_ERROR_STOP=1 -v schema=assessment-platform -v retention_days=30 \
  -f /cleanup/data-cleanup.sql >/dev/null 2>&1; then
  echo 'Incorrect database credentials unexpectedly succeeded' >&2
  exit 1
fi

psql_container -c 'INSERT INTO "assessment-platform".assessment (uuid, created_at, type) VALUES (md5('\''concurrent'\'')::uuid, now() - interval '\''40 days'\'', '\''TEST'\'')' >/dev/null
mkfifo "$test_dir/writer"
psql_container < "$test_dir/writer" > "$test_dir/writer.log" 2>&1 &
writer_pid=$!
exec 3> "$test_dir/writer"
printf '%s\n' \
  'BEGIN;' \
  'INSERT INTO "assessment-platform".event (uuid, created_at, data, assessment_uuid, user_details_uuid, position) VALUES (md5('\''concurrent-event'\'')::uuid, now(), '\''{"type":"Test"}'\'', md5('\''concurrent'\'')::uuid, md5('\''user'\'')::uuid, 0);' \
  '\! touch /tmp/cleanup-writer-ready' >&3
deadline=$((SECONDS + 60))
until docker exec "$container_name" test -f /tmp/cleanup-writer-ready; do
  if (( SECONDS >= deadline )) || ! kill -0 "$writer_pid" 2>/dev/null; then
    cat "$test_dir/writer.log" >&2
    echo 'Concurrent writer did not become ready' >&2
    exit 1
  fi
done
result=$(psql_container -v schema=assessment-platform -v retention_days=30 -f /cleanup.sql)
assert_equals "$(printf '%s\n' "$result" | tail -n 1)" 'deleted=0'
printf 'COMMIT;\n\\q\n' >&3
exec 3>&-
wait "$writer_pid"
result=$(psql_container -v schema=assessment-platform -v retention_days=30 -f /cleanup.sql)
assert_equals "$(printf '%s\n' "$result" | tail -n 1)" 'deleted=0'
assert_equals "$(psql_container -c 'SELECT count(*) FROM "assessment-platform".event WHERE assessment_uuid = md5('\''concurrent'\'')::uuid')" 1

psql_container -f - >/dev/null <<'SQL'
CREATE SCHEMA "custom cleanup";
CREATE TABLE "custom cleanup".assessment (uuid UUID PRIMARY KEY, created_at TIMESTAMPTZ NOT NULL);
CREATE TABLE "custom cleanup".event (assessment_uuid UUID REFERENCES "custom cleanup".assessment(uuid) ON DELETE CASCADE, created_at TIMESTAMPTZ NOT NULL);
INSERT INTO "custom cleanup".assessment VALUES (md5('custom')::uuid, now() - interval '15 days');
SQL
result=$(psql_container -v 'schema=custom cleanup' -v retention_days=10 -f /cleanup.sql)
assert_equals "$(printf '%s\n' "$result" | tail -n 1)" 'deleted=1'
if psql_container -v schema=missing-schema -v retention_days=30 -f /cleanup.sql >/dev/null 2>&1; then
  echo 'Missing schema unexpectedly succeeded' >&2
  exit 1
fi

psql_container -f - >/dev/null <<'SQL'
INSERT INTO "assessment-platform".assessment (uuid, created_at, type)
VALUES (md5('locked')::uuid, now() - interval '40 days', 'TEST');
CREATE FUNCTION "assessment-platform".test_cleanup_lock() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(4242);
  RETURN OLD;
END;
$$;
CREATE TRIGGER test_cleanup_lock BEFORE DELETE ON "assessment-platform".assessment
FOR EACH ROW EXECUTE FUNCTION "assessment-platform".test_cleanup_lock();
SQL
mkfifo "$test_dir/blocker"
psql_container < "$test_dir/blocker" > "$test_dir/blocker.log" 2>&1 &
blocker_pid=$!
exec 4> "$test_dir/blocker"
printf '%s\n' 'SELECT pg_advisory_lock(4242);' '\! touch /tmp/cleanup-blocker-ready' >&4
deadline=$((SECONDS + 60))
until docker exec "$container_name" test -f /tmp/cleanup-blocker-ready; do
  if (( SECONDS >= deadline )) || ! kill -0 "$blocker_pid" 2>/dev/null; then
    cat "$test_dir/blocker.log" >&2
    echo 'Cleanup blocker did not become ready' >&2
    exit 1
  fi
done
docker exec -i -e PGAPPNAME=cleanup-test-job "$container_name" psql -X -qAt -U postgres \
  -v ON_ERROR_STOP=1 -v schema=assessment-platform -v retention_days=30 -f /cleanup.sql \
  > "$test_dir/cleanup.log" 2>&1 &
cleanup_pid=$!
deadline=$((SECONDS + 60))
until [[ "$(psql_container -c "SELECT count(*) FROM pg_stat_activity WHERE application_name = 'cleanup-test-job' AND wait_event = 'advisory'")" == 1 ]]; do
  if (( SECONDS >= deadline )) || ! kill -0 "$cleanup_pid" 2>/dev/null; then
    cat "$test_dir/cleanup.log" >&2
    echo 'Cleanup did not reach the locked delete' >&2
    exit 1
  fi
done
docker exec -i -e PGAPPNAME=cleanup-test-writer "$container_name" psql -X -qAt -U postgres -v ON_ERROR_STOP=1 \
  -c 'INSERT INTO "assessment-platform".event (uuid, created_at, data, assessment_uuid, user_details_uuid, position) VALUES (md5('\''locked-event'\'')::uuid, now(), '\''{"type":"Test"}'\'', md5('\''locked'\'')::uuid, md5('\''user'\'')::uuid, 0)' \
  > "$test_dir/late-writer.log" 2>&1 &
late_writer_pid=$!
deadline=$((SECONDS + 60))
until [[ "$(psql_container -c "SELECT count(*) FROM pg_stat_activity WHERE application_name = 'cleanup-test-writer' AND wait_event_type = 'Lock'")" == 1 ]]; do
  if (( SECONDS >= deadline )) || ! kill -0 "$late_writer_pid" 2>/dev/null; then
    cat "$test_dir/late-writer.log" >&2
    echo 'Concurrent writer did not wait for cleanup' >&2
    exit 1
  fi
done
printf 'SELECT pg_advisory_unlock(4242);\n\\q\n' >&4
exec 4>&-
wait "$blocker_pid"
wait "$cleanup_pid"
assert_equals "$(tail -n 1 "$test_dir/cleanup.log")" 'deleted=1'
if wait "$late_writer_pid"; then
  echo 'Writer unexpectedly inserted an event for a deleted assessment' >&2
  exit 1
fi
if ! grep -q 'violates foreign key constraint' "$test_dir/late-writer.log"; then
  cat "$test_dir/late-writer.log" >&2
  exit 1
fi

echo 'CLEANUP_TEST_PASS deleted=3 retained=5 concurrent_event=retained'