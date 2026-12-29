# Reports, metrics and notifications

Back to the [README](../README.md) · [Configuration](configuration.md) · [Examples](examples.md)

Every run produces a report. In `scheduled` mode it also updates Prometheus metrics, and failures can be sent to
Google Chat, Slack, e-mail or any webhook.

## Reports

Reports are written to `report-dir` (`./reports` by default; the Docker image uses `/reports`).

| File | For | Contents |
|---|---|---|
| `report-<time>-<id>.html`, `latest.html` | people | status, backup details, restore time per target, a table of every check and, per target, a collapsible list of all tables with exact row counts |
| `report-<time>-<id>.json`, `latest.json` | machines | the same data (the table list is under `tables`) |
| `history.json` | the tool | previous successful runs, used by `max-drop-percent` and to restore the "last success" metric after a restart |

The HTML report is one self-contained file (no scripts, no external resources, all values escaped), so it can be
opened from disk, attached to an e-mail or served as a static file. Row counts are exact `count(*)` taken right after
the restore. Tables that belong to an extension are not listed.

The **exit code** of a run-once check is the short answer: `0` = OK, `1` = the run failed (the backup could not
be fetched or restored, or a check failed), `2` = the tool could not do its job (for example Docker is not reachable).

Example JSON report (shortened):

```json
{
  "runId" : "3f9a1c2e",
  "status" : "OK",
  "durationMs" : 61342,
  "problems" : [ ],
  "source" : {
    "type" : "http", "file" : "db-latest.dump", "sizeBytes" : 104857600,
    "ageSeconds" : 5400, "sha256" : "2cf24d...", "checksumVerified" : true,
    "dumpFormat" : "CUSTOM", "dumpServerVersion" : "16.4 (Debian 16.4-1.pgdg120+2)"
  },
  "targets" : [ {
    "name" : "production", "image" : "postgres:16.4", "ok" : true, "serverVersion" : "16.4",
    "startupMs" : 3120, "restoreMs" : 41230, "warnings" : [ ],
    "checks" : [
      { "name" : "connectivity", "status" : "PASSED", "durationMs" : 12, "message" : "connected to 'restored'" },
      { "name" : "table-rows: patients", "status" : "PASSED", "durationMs" : 35, "message" : "1500 rows (previous run: 1498)" }
    ]
  } ]
}
```

### Keeping the report directory small

Reports are never deleted unless you ask for it: set `keep-reports: 100` to keep the 100 newest and delete older ones
(JSON and HTML together) after every run. `latest.*` and `history.json` are never touched, and neither is any other
file in the directory. The default `0` keeps everything.

## Web UI

In `scheduled` mode the tool can show the history of its runs in a browser. The page is served by the same process
(port 8080 of the Docker image), reads the reports from `report-dir` and has no database, so the history is exactly
what is in that directory, including runs from before you switched the UI on.

```yaml
pg-restore-check:
  mode: scheduled
  schedule: "0 0 3 * * *"
  keep-reports: 100
  web:
    enabled: true
    auth:
      enabled: true                    # optional, off by default: ask for a login
      username: admin
      password-from-env: UI_PASSWORD   # the variable holds the password
```

| Path | Contents |
|---|---|
| `/ui` | the recent runs, newest first: status, time, duration, backup and age, targets, failed checks. Refreshes itself every minute |
| `/ui/runs/{id}` | the full report of one run (the same page as the HTML report), with a link to its JSON |
| `/api/runs?limit=20` | the recent runs as JSON (id, status, times, backup, failed checks) |
| `/api/runs/{id}` | the stored JSON report of one run |

The pages show times in the time zone of your browser. That is done by one small inline script, the only one the
Content-Security-Policy allows (by its hash); without JavaScript the times are shown in UTC. The JSON API and the
report files always use UTC.

The ids are the report file names without the extension (`report-20261222T030000Z-3f9a1c2e`). Anything that is not
exactly such a name is answered with 404, so no other file can be reached through the UI.

**Security.** The pages show table names, error messages and file names of your environment.
* The UI is off unless you enable it, and `/actuator` (health, metrics) is not covered by its password.
* Switch on `web.auth.enabled` (with `username` and `password-from-env`) to require HTTP Basic authentication.
  Without it anyone who can reach the port sees everything. The password travels with every request,
  so put TLS in front of it (a reverse proxy) as soon as the UI is reachable over a network. There is no limit on
  failed attempts.
* Do not publish the port on the internet. Publish it on a private interface (`-p 127.0.0.1:8080:8080`) and let a
  reverse proxy or VPN do the rest.

## Prometheus metrics

Available in `scheduled` mode at `/actuator/prometheus`.

| Metric | Meaning |
|---|---|
| `pg_restore_check_last_status` | 1 = last run OK, 0 = failed (checks failed or the run errored), -1 = no run yet |
| `pg_restore_check_last_success_timestamp_seconds` | Unix time of the last success (survives restarts) |
| `pg_restore_check_last_run_timestamp_seconds` | Unix time of the last run |
| `pg_restore_check_backup_age_seconds` / `_backup_size_bytes` | age and size of the backup used |
| `pg_restore_check_restore_duration_seconds{target}` | restore time = your measured RTO |
| `pg_restore_check_failed_checks{target}` / `_failed_checks_total_count` | failed checks |
| `pg_restore_check_table_rows{target,table}` | row count of a table in the restored backup, only for the tables listed in [`metrics.table-rows`](configuration.md#metrics) |

`table_rows` shows the state of the **backup**, not of production, and changes once per run, so a Grafana panel
steps from one run to the next. `table` is `schema.table`. A listed table that is missing from the backup reports
`-1`. When a restore fails the last known values are kept (watch `last_status` for that). Example for Grafana:
`pg_restore_check_table_rows{table="public.patients"}`, or growth over a week:
`delta(pg_restore_check_table_rows{table="public.patients"}[7d])`.

> **Note:** the metric follows the Prometheus convention for health gauges (like `up`): **1 is healthy, 0 is
> broken**. This is the opposite of the process exit code in `run-once` mode (0 = OK, 1 = FAILED, 2 = ERROR).
> The metric does not distinguish FAILED from ERROR; both are 0. See the report for the details.

Alert ideas: `pg_restore_check_last_status == 0`, or
`time() - pg_restore_check_last_success_timestamp_seconds > 8 * 86400` (also catches "the check stopped running").

Never expose the metrics port publicly.

## Notifications

Any combination of the channels below can be configured. Failures are always sent, successes only with
`notify.on-success: true`. A run that is `OK` with a warning counts as a success. URLs, tokens and passwords are
read from environment variables: they never go into the config file or the logs. A notification that cannot be
delivered is logged and does not change the result of the run.

```yaml
pg-restore-check:
  notify:
    google-chat-webhook-env: GCHAT_WEBHOOK
    slack-webhook-env: SLACK_WEBHOOK
    webhook:
      url-env: REPORT_WEBHOOK
      authorization-env: REPORT_WEBHOOK_AUTH   # optional
    email:
      host: smtp.example.com
      security: starttls                       # starttls (587), tls (465) or none (25)
      username: backup-check@example.com       # leave out for a server without login
      password-from-env: SMTP_PASSWORD
      from: backup-check@example.com
      to: [ops@example.com, dba@example.com]
    on-success: false
```

### Google Chat and Slack

Both use an *incoming webhook* of the channel and get the same short message: status, backup, one line per target,
failed checks and warnings.

### Generic webhook

The whole report, the same JSON as in `report-dir`, is sent with `POST` and `Content-Type: application/json`.
`authorization-env` names a variable whose value becomes the `Authorization` header, for example `Bearer <token>`.
Use it for your own service, or for a tool that turns JSON into tickets or pages. A plain `http://` URL is refused;
for an endpoint in a trusted network set `webhook.allow-insecure-http: true`.

### E-mail

The subject is `pg-restore-check: <status> (<backup file>)`, the text is the same summary as in the chats. With
`starttls` and `tls` the certificate of the server is checked; `starttls` never falls back to plain text. `none` is
for a relay in a trusted network and does not allow a password. When the server refuses some of the addresses, the
others still get the message and the refusal is logged.

To add another channel, implement `Notifier` and register it as a Spring bean.
