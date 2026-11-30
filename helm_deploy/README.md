# Deployment Notes

This helm deployment makes use of the generic-service chart, see chart documentation here:

<https://github.com/ministryofjustice/hmpps-helm-charts/tree/main/charts/generic-service>

## Assessment cleanup

The optional `dataCleanup` CronJob deletes assessments that were created before the retention cutoff and have no event at or after it. The retention period is measured in days and the default of 30 is a placeholder pending the ATE-11 decision. Events marked as deleted count as activity; timeline-only entries do not. Database cascades remove associated identifiers, events, aggregates and timeline entries, but not `user_details`.

| Value | Default | Description |
| --- | --- | --- |
| `dataCleanup.enabled` | `false` | Create the CronJob and its SQL ConfigMap. |
| `dataCleanup.schedule` | `0 2 * * *` | Cron schedule, in UTC. |
| `dataCleanup.retentionDays` | `30` | Positive integer; replace with the agreed retention period. |
| `dataCleanup.schema` | `assessment-platform` | PostgreSQL schema containing the assessment tables. |

The CronJob requires Kubernetes support for `spec.timeZone`. It uses the database credentials in `rds-aurora-instance-output`; the database user needs permission to read and delete the affected records and create temporary tables. Runs do not overlap and report `deleted=<count>` on success. A failed SQL statement fails the job. Busy assessment rows are skipped until a later run; a concurrent writer can fail if cleanup locks and deletes its assessment first.

Direct SQL deletion does not evict Redis entries. Cached assessment data can remain until its existing 10-minute TTL expires. Confirm this, the activity rule, any trainer exemptions and audit requirements with L&D/product before enabling cleanup.

Training enables cleanup with the provisional 30-day retention period. The main-branch pipeline deploys training after the dev checks pass, so merging this change can start scheduled deletion at the next run. Before merging, confirm the ATE-11 retention decision, all prerequisites and reviewer verification against an isolated non-production database. For a live training check, inspect the complete set of eligible assessments and confirm backups and approval before triggering the job: it deletes all eligible assessments, not just test fixtures. Record logs and before/after counts in ATE-21.

Run the isolated PostgreSQL integration test with `bash scripts/test-data-cleanup.sh`; it creates and removes its own Docker container and applies the application's migrations.

