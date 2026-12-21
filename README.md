# pg-restore-check

Automatically restore your PostgreSQL backups in a throwaway Docker container and verify they actually work.

[![build](https://github.com/coderion/pg-restore-check/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/coderion/pg-restore-check/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

> Untested backups are just hopes.

## The problem

A backup job that exits with code 0 proves very little. The file may be truncated, stale, taken from the wrong
server, impossible to restore on the Postgres version you actually run, or restorable but missing last week's data.
You find out during the outage. `pg-restore-check` runs the drill continuously and tells you early:

* the newest backup is **fresh** (`max-age`) and its **SHA-256** matches,
* it restores on the **right Postgres version(s)** (several targets at once, e.g. production 16 and upgrade candidate 17),
* it contains **sensible data** (row counts, trends, freshness, your own SQL, foreign keys, expected indexes/constraints),
* you know the **real restore time** (your RTO) and get **metrics and alerts** when anything is wrong.

## Quick start

Requirements: Java 21 + Maven (or Docker), and a reachable Docker daemon.

```bash
mvn -DskipTests package

# one check, exit code 0 = OK, 1 = backup/check failed, 2 = configuration or environment error
java -jar target/pg-restore-check-*.jar \
  --spring.config.additional-location=file:./examples/application-example.yml \
  --pg-restore-check.mode=run-once
```

Run-once is what you want in cron or CI. For a long-running instance with a cron schedule and Prometheus metrics use
`--pg-restore-check.mode=scheduled`.

### Docker

The image contains only the tool; Postgres containers are started through the **host's** Docker daemon, so the
container needs the Docker socket and a few paths that are identical inside and outside of it (see the note below).

**1. Build the image**

```bash
docker build -t coderion/pg-restore-check .
```

**2. Run a single check** (run-once is the image's default; the container's exit code is the result: 0 = OK,
1 = FAILED, 2 = error)

```bash
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v /var/backups/postgres:/var/backups/postgres:ro \
  -v "$PWD/reports:/reports" \
  -v "$PWD/my-config.yml:/config/application.yml:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  coderion/pg-restore-check
```

`my-config.yml` is a copy of [examples/application-example.yml](examples/application-example.yml) adapted to your
setup. Pass secrets (`BACKUP_TOKEN`, `GCHAT_WEBHOOK`, ...) as environment variables (`-e BACKUP_TOKEN`), never inside
the config file. `SPRING_CONFIG_ADDITIONAL_LOCATION` must point to a **file** (or a directory containing
`application.yml`); a directory holding only `application-example.yml` is not loaded.

**3. Run continuously** (cron schedule, Prometheus metrics on `127.0.0.1:8080/actuator/prometheus`)

```bash
docker run -d --name pg-restore-check --restart unless-stopped \
  -p 127.0.0.1:8080:8080 \
  ...same -v / -e options as above... \
  coderion/pg-restore-check --pg-restore-check.mode=scheduled
```

Scheduled mode requires `schedule` (Spring cron, 6 fields) in the config or `-e PG_RESTORE_CHECK_SCHEDULE="0 0 3 * * *"`;
add `-e PG_RESTORE_CHECK_RUN_ON_STARTUP=true` to also run once at startup.

Or with Compose: edit [docker-compose.yml](docker-compose.yml) (config file, source, paths), then
`BACKUP_TOKEN=... docker compose up -d`.

Ready-to-copy commands for Linux, Windows, S3, HTTP and SFTP are in [Usage examples](#usage-examples).

> **Security warning.** The tool starts containers through the Docker API. Mounting `/var/run/docker.sock` gives the
> process (and anything that can exploit it) **root-equivalent control of the host**. Run it on a dedicated host or VM,
> never expose the metrics port publicly, and prefer a rootless Docker daemon or a socket proxy that only allows
> container create/start/exec/remove if you can.
>
> Because the *host's* Docker daemon bind-mounts the backup into the Postgres container, paths must be identical
> inside and outside the tool's container: mount the work directory (`docker.work-dir`) and any local backup
> directory at the same path on both sides, as in the example above.

## Usage examples

Every example below restores a backup into `postgres:16.4` (the sample also into `postgres:17`) and runs a few checks.
The container's exit code is the result: `0` = OK, `1` = FAILED, `2` = configuration or environment error. Reports
are written to `reports/`. All hosts, buckets and tokens are fictional: replace them with your own.

* [1. Bundled sample dump](#1-bundled-sample-dump) — try the tool without any setup (jar, Linux, Windows)
* [2. S3 / MinIO](#2-s3--minio)
* [3. HTTP(S)](#3-https)
* [4. SFTP](#4-sftp)

**Docker on Windows.** The Docker daemon, not the tool's container, bind-mounts the backup into the Postgres
container, so every host path the tool uses must have the same name inside the container. Docker Desktop understands
`/c/Users/...` as `C:\Users\...`, therefore the Windows examples mount each Windows folder at its `/c/...` path.
(Linux and WSL need no such mapping.)

### 1. Bundled sample dump

[`examples/sample-backup/`](examples/sample-backup) contains a small fictional dump (`sample.dump`, custom format,
Postgres 16, 1200 patients, 3000 visits) with its SHA-256 sidecar, and `application-sample.yml` to restore it.
`generate.sh` rebuilds the dump from `seed.sql`. Expected result: both targets restore, 7 checks pass for each, exit
code 0, `reports/latest.json` has status `OK`.

**Java (any OS)**, after `mvn -DskipTests package`, from the repository root:

```bash
java -jar target/pg-restore-check-0.1.0-SNAPSHOT.jar --spring.config.additional-location=examples/sample-backup/application-sample.yml
```

**Docker, Linux / WSL**, after `docker build -t coderion/pg-restore-check .`, from the repository root (the backup is used in
place, so it is mounted at the same path on both sides):

```bash
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v "$PWD/examples/sample-backup:$PWD/examples/sample-backup:ro" \
  -v "$PWD/reports:/reports" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION="file:$PWD/examples/sample-backup/application-sample.yml" \
  -e PG_RESTORE_CHECK_SOURCE_PATH="$PWD/examples/sample-backup" \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  coderion/pg-restore-check
```

**Docker, Windows (PowerShell)**, Docker Desktop with Linux containers, from the repository root. `$posix` turns
`C:/Users/jan/pg-restore-check` into `/c/Users/jan/pg-restore-check`:

```powershell
$root  = (Get-Location).Path -replace '\\','/'
$posix = '/' + $root.Substring(0,1).ToLower() + $root.Substring(2)
New-Item -ItemType Directory -Force reports, work | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${root}/work:${posix}/work" `
  -v "${root}/examples/sample-backup:${posix}/examples/sample-backup:ro" `
  -v "${root}/reports:/reports" `
  -e "SPRING_CONFIG_ADDITIONAL_LOCATION=file:${posix}/examples/sample-backup/application-sample.yml" `
  -e "PG_RESTORE_CHECK_SOURCE_PATH=${posix}/examples/sample-backup" `
  -e "PG_RESTORE_CHECK_DOCKER_WORK_DIR=${posix}/work" `
  coderion/pg-restore-check
```

In Git Bash the same works with `MSYS_NO_PATHCONV=1` set and the folders given as `C:/...:/c/...` pairs.

### 2. S3 / MinIO

The newest object under `bucket`/`prefix` that matches `pattern` is downloaded into the work directory, verified
against the `<object>.sha256` sidecar and restored. Credentials come from the standard AWS provider chain; in a
container pass them as environment variables, never in the config file. Save as `s3-config.yml`:

```yaml
pg-restore-check:
  source:
    type: s3
    bucket: example-backups
    prefix: postgres/daily/
    pattern: "*.dump"
    region: eu-central-1
    # endpoint: https://minio.example.com   # S3-compatible stores (MinIO, Ceph, ...)
    # path-style-access: true               # usually needed together with endpoint
    checksum-suffix: .sha256                # optional sidecar object next to the backup
    max-age: 26h
  targets:
    - name: production
      image: postgres:16.4
  checks:
    - table: patients
      min-rows: 1000
    - foreign-keys: true
```

**Linux / WSL**

```bash
export AWS_ACCESS_KEY_ID=...        # use a read-only key for this bucket
export AWS_SECRET_ACCESS_KEY=...
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v "$PWD/reports:/reports" \
  -v "$PWD/s3-config.yml:/config/application.yml:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY \
  coderion/pg-restore-check
```

**Windows (PowerShell)**

```powershell
$env:AWS_ACCESS_KEY_ID     = '...'   # use a read-only key for this bucket
$env:AWS_SECRET_ACCESS_KEY = '...'
$root  = (Get-Location).Path -replace '\\','/'
$posix = '/' + $root.Substring(0,1).ToLower() + $root.Substring(2)
New-Item -ItemType Directory -Force reports, work | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${root}/work:${posix}/work" `
  -v "${root}/reports:/reports" `
  -v "${root}/s3-config.yml:/config/application.yml:ro" `
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml `
  -e "PG_RESTORE_CHECK_DOCKER_WORK_DIR=${posix}/work" `
  -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY `
  coderion/pg-restore-check
```

Only the config file and the work directory are mounted: nothing else is needed because the backup is downloaded.
On an EC2 instance or in ECS/EKS use the instance or task role instead of keys.

### 3. HTTP(S)

One URL, downloaded over HTTPS into the work directory. A `{date}` placeholder in `url` is replaced with the current
date and, if that file does not exist yet, with up to `date-lookback-days` earlier days. The authorization header
value is read from an environment variable and is sent only to the origin of `url`. Save as `http-config.yml`:

```yaml
pg-restore-check:
  source:
    type: http
    url: https://backup.example.com/db-latest.dump      # a fixed URL, or a presigned URL
    # url: https://backup.example.com/db-{date}.dump    # dated file names; tries today, then up to date-lookback-days back
    # date-format: yyyy-MM-dd
    # date-lookback-days: 2
    auth:
      header: Authorization
      value-from-env: BACKUP_TOKEN                      # the variable holds the whole value, e.g. "Bearer abc123"
    checksum-url: https://backup.example.com/db-latest.dump.sha256   # a fixed URL: {date} is only replaced in `url`
    max-age: 26h
    max-size: 20GB
    download-timeout: 2h
  targets:
    - name: production
      image: postgres:16.4
  checks:
    - table: patients
      min-rows: 1000
    - foreign-keys: true
```

**Linux / WSL**

```bash
export BACKUP_TOKEN="Bearer abc123"
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v "$PWD/reports:/reports" \
  -v "$PWD/http-config.yml:/config/application.yml:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  -e BACKUP_TOKEN \
  coderion/pg-restore-check
```

**Windows (PowerShell)**

```powershell
$env:BACKUP_TOKEN = 'Bearer abc123'
$root  = (Get-Location).Path -replace '\\','/'
$posix = '/' + $root.Substring(0,1).ToLower() + $root.Substring(2)
New-Item -ItemType Directory -Force reports, work | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${root}/work:${posix}/work" `
  -v "${root}/reports:/reports" `
  -v "${root}/http-config.yml:/config/application.yml:ro" `
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml `
  -e "PG_RESTORE_CHECK_DOCKER_WORK_DIR=${posix}/work" `
  -e BACKUP_TOKEN `
  coderion/pg-restore-check
```

Plain `http://` URLs are rejected unless `allow-insecure-http: true` is set (not recommended). Tokens and query strings
of URLs are never written to logs.

### 4. SFTP

The newest regular file in `remote-dir` that matches `pattern` is downloaded into the work directory, verified against
the `<file>.sha256` sidecar (if `checksum-suffix` is set) and restored. The server's host key is checked against a
`known_hosts` file, so a man-in-the-middle cannot hand the tool a doctored backup. The private key (or password) is
read from the environment variables named in the config and is never logged. Save as `sftp-config.yml`:

```yaml
pg-restore-check:
  source:
    type: sftp
    host: backup.example.com
    # port: 22
    username: restore-check
    remote-dir: /backups/postgres
    pattern: "*.dump"
    private-key-file-from-env: SFTP_KEY_FILE        # the variable holds the PATH of an unencrypted or passphrase-protected key
    # private-key-passphrase-from-env: SFTP_KEY_PASSPHRASE
    # password-from-env: SFTP_PASSWORD              # instead of (or in addition to) the key
    known-hosts-file: /config/known_hosts
    checksum-suffix: .sha256                        # optional sidecar next to the backup
    max-age: 26h
    max-size: 20GB
  targets:
    - name: production
      image: postgres:16.4
  checks:
    - table: patients
      min-rows: 1000
    - foreign-keys: true
```

Create the `known_hosts` file once and **compare the fingerprint with the one your server administrator gave you**
before trusting it (`ssh-keyscan` only shows what the network answers right now):

```bash
ssh-keyscan -t ed25519 backup.example.com > known_hosts
ssh-keygen -lf known_hosts            # prints the SHA256 fingerprint to compare
```

Use a dedicated account with read-only access to the backup directory. The tool never writes to the server.

**Linux / WSL**

```bash
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v "$PWD/reports:/reports" \
  -v "$PWD/sftp-config.yml:/config/application.yml:ro" \
  -v "$PWD/known_hosts:/config/known_hosts:ro" \
  -v "$HOME/.ssh/restore-check_ed25519:/config/id_key:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  -e SFTP_KEY_FILE=/config/id_key \
  coderion/pg-restore-check
```

**Windows (PowerShell)**

```powershell
$root  = (Get-Location).Path -replace '\\','/'
$posix = '/' + $root.Substring(0,1).ToLower() + $root.Substring(2)
New-Item -ItemType Directory -Force reports, work | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${root}/work:${posix}/work" `
  -v "${root}/reports:/reports" `
  -v "${root}/sftp-config.yml:/config/application.yml:ro" `
  -v "${root}/known_hosts:/config/known_hosts:ro" `
  -v "$env:USERPROFILE\.ssh\restore-check_ed25519:/config/id_key:ro" `
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml `
  -e "PG_RESTORE_CHECK_DOCKER_WORK_DIR=${posix}/work" `
  -e SFTP_KEY_FILE=/config/id_key `
  coderion/pg-restore-check
```

A server whose key is missing from, or differs from, `known_hosts` is rejected with a message that names the key's
fingerprint. `insecure-skip-host-key-check: true` turns the check off (a warning is logged on every run; not
recommended). Only regular files are considered: symbolic links on the server are skipped.

### Scheduled mode

Any example above runs continuously (cron schedule, Prometheus metrics on `127.0.0.1:8080/actuator/prometheus`)
when `docker run --rm` becomes `docker run -d --restart unless-stopped -p 127.0.0.1:8080:8080` and
`--pg-restore-check.mode=scheduled` is appended after the image name. Set `schedule` in the config or pass
`-e PG_RESTORE_CHECK_SCHEDULE="0 0 3 * * *"`.

## How it works

1. **Select** the newest backup from the configured source and download it to an owner-only temporary file
   (local files are used in place and never modified).
2. **Verify** SHA-256 (if configured) and age.
3. Read the dump header to detect the format and the **version of the server that produced it**.
4. For every target: start `postgres:<tag>` with a random password, bind-mount the backup read-only, run
   `pg_restore` (or `psql` for plain SQL) **inside the container**, so client and server versions always match, and
   measure the time.
5. Run the **checks** over JDBC.
6. Remove container, volumes and temporary files — also after failures — and write the **report**, update
   **metrics** and send a **notification**.

Containers are labelled `pl.coderion.pg-restore-check`; leftovers of a crashed run are removed at the start of
the next run (older than `docker.stale-container-age`, default 1 h).

## Backup sources

| `type` | Selection | Notes |
|---|---|---|
| `local` | newest file in `path` matching `pattern` (glob, or `regex:<expr>`) by modification time | Local dir or network share. Used in place, read-only. |
| `s3` | newest object under `bucket`/`prefix` whose file name matches `pattern` | Credentials from the standard AWS chain (env vars, profile, instance role). `endpoint` + `path-style-access: true` for MinIO. |
| `http` | one `url`, optionally with `{date}` (`date-format`, falls back `date-lookback-days` days) | HTTPS required, certificate verified. Streams to disk, `max-size`, `download-timeout`, resumes with `Range`. Date from `Last-Modified` or from the file name. |
| `sftp` | newest regular file in `remote-dir` whose name matches `pattern` | Host key checked against `known-hosts-file`; key (`private-key-file-from-env`) or `password-from-env`. `max-size`, `download-timeout`, `max-retries`. |

Common options: `max-age`, and a checksum from one of `checksum` (value), `checksum-url` or `checksum-suffix`
(sidecar `<backup>.sha256`; accepts plain hex or `sha256sum` output). A mismatch is a failure and the backup is not
restored. For HTTP, `auth.header` + `auth.value-from-env` sends a header whose value comes from an environment
variable; it is only sent to the origin of `url` and dropped on redirects to other origins. Presigned URLs work as
they are. `allow-insecure-http: true` disables the HTTPS requirement (not recommended). Tokens, passwords and query
strings of URLs are never logged.

Extension points: implement `BackupSource` (e.g. a decorator that decrypts GPG/age files and returns a handle to the
plain file).

## Postgres versions

```yaml
targets:
  - name: production            # shown in reports and metrics
    image: postgres:16.4        # full tag, or your own image (PostGIS, pgvector, ...)
    extensions: [pgcrypto]      # CREATE EXTENSION before restoring
    initdb-args: "--locale=pl_PL.UTF-8 --encoding=UTF8"
    server-args: ["-c", "shared_buffers=512MB"]
    startup-timeout: 2m
    restore-timeout: 2h
    jobs: 4                     # pg_restore --jobs
  - name: upgrade-candidate
    image: postgres:17
```

Every target gets its own result. The tool reads the server version from the dump header and **warns when the dump
comes from a newer major version than the target** (a logical dump does not restore on an older server).
`pg_restore` runs with `--no-owner --no-privileges --exit-on-error`, so missing roles do not matter but any real
error fails the target.

Supported dump formats: `pg_dump -Fc` (custom, recommended), tar, and plain SQL (use `--no-owner` for plain dumps).

`pg_dump -n public` (for example the schema chosen in pgAdmin) writes `CREATE SCHEMA public` into the archive, which a
fresh database already has. For custom and tar archives the tool skips just that one entry, so such backups restore
normally. For plain SQL dumps remove the statement or dump without `-n public`, otherwise the restore stops with
"schema public already exists".
Physical backups (`pg_basebackup`, WAL archives) are out of scope; note that they only work with the **same major
version** of Postgres.

## Checks

`connectivity` always runs first. The `checks:` list enables more; one entry may enable several:

```yaml
checks:
  - table: patients             # [schema.]table
    min-rows: 1000
    max-rows: 5000000
    max-drop-percent: 20        # vs. the previous successful run (history.json in report-dir)
  - table: visits
    freshness-column: visited_at   # newest value must be younger than freshness-max-age
    freshness-max-age: 48h
  - name: recent visits
    sql: "select count(*) from visits where visited_at > now() - interval '7 days'"
    expect: "> 0"               # > >= < <= = != or a plain value; first column of first row
  - foreign-keys: true          # anti-join over every foreign key, no orphaned rows
    indexes: [idx_visits_patient]
    constraints: [visits_patient_id_fkey]
```

Custom checks: implement `Check` and register a `CheckProvider` bean. Each check yields status, duration and message.

## Reporting

* **JSON report** per run in `report-dir` (`report-<time>-<id>.json`, plus `latest.json`) for machines.
* **HTML report** next to it (`report-<time>-<id>.html`, plus `latest.html`) for humans: status, backup details,
  per-target restore times, a table of every check and, per target, a collapsible list of all tables with their
  exact row counts (`count(*)` right after the restore; the JSON report has the same list under `tables`). It is one
  self-contained file (no scripts, no external resources, all values escaped), so it can be opened from disk, attached
  to an e-mail or served as a static file.
* **Prometheus metrics** (scheduled mode, `/actuator/prometheus`):

| Metric | Meaning |
|---|---|
| `pg_restore_check_last_status` | 1 = last run OK, 0 = failed, -1 = no run yet |
| `pg_restore_check_last_success_timestamp_seconds` | Unix time of the last success (survives restarts) |
| `pg_restore_check_last_run_timestamp_seconds` | Unix time of the last run |
| `pg_restore_check_backup_age_seconds` / `_backup_size_bytes` | age and size of the backup used |
| `pg_restore_check_restore_duration_seconds{target}` | restore time = your measured RTO |
| `pg_restore_check_failed_checks{target}` / `_failed_checks_total_count` | failed checks |

Grafana alert ideas: `pg_restore_check_last_status == 0`, or
`time() - pg_restore_check_last_success_timestamp_seconds > 8 * 86400` (also catches "the check stopped running").
* **Google Chat**: `notify.google-chat-webhook-env` names the environment variable holding the webhook URL. Failures
  are always sent, successes with `on-success: true`. Implement `Notifier` for e-mail/Slack.

Example report (shortened):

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

## Configuration reference

See [examples/application-example.yml](examples/application-example.yml). It is a standard Spring Boot configuration:
use `--spring.config.additional-location`, or environment variables such as `PG_RESTORE_CHECK_MODE`. `docker.host`
overrides `DOCKER_HOST`; `docker.connect-mode` (`auto`, `published-port`, `container-ip`) controls how JDBC reaches the
database (published on `127.0.0.1` when running on a host, container IP when the tool itself runs in Docker);
`docker.work-dir` is where temporary downloads are stored (needs enough free space for the backup).

## Known limitations

* The Docker daemon must be reachable; Windows containers are not supported.
* Downloaded backups need free disk space equal to their size (local backups are used in place).
* Gzip-compressed plain dumps are not supported; use `-Fc` or an uncompressed `.sql`.
* Row counts use exact `count(*)`, which can be slow on very large tables.
* `--no-owner --no-privileges` means ownership and grants are not verified.
* Only one run executes at a time per process; several processes sharing a Docker daemon can see each other's
  containers as "stale" if `stale-container-age` is set very low.
* Health of the *source database* is not checked, only that the backup restores and looks right.

## Roadmap

* Encrypted backups (GPG, age; extension points exist: `BackupSource` decorators).
* Physical backups and point-in-time recovery from WAL archives.
* E-mail and Slack notifiers; Prometheus textfile/pushgateway output for run-once mode.
* Web UI with run history.
* Sampling-based row counts for huge tables; more built-in checks (sequence values, checksums per table).

## Development

```bash
mvn test      # fast unit tests (no Docker needed, except WireMock needs loopback networking)
mvn verify    # + integration tests with real Postgres and MinIO containers (needs Docker)
```

See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md). Licensed under the
[Apache License 2.0](LICENSE).

<!--
Suggested GitHub description: Automatically restore your PostgreSQL backups in a throwaway Docker container and verify they actually work.
Topics: postgresql, backup, disaster-recovery, docker, spring-boot, devops, monitoring
(also in docs/github-metadata.md)
-->
