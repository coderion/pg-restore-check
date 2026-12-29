# Configuration

Back to the [README](../README.md) · [Examples](examples.md) · [Reports and metrics](reporting.md)

The tool is configured with one YAML file, with environment variables, or with both (environment variables win).
A complete, commented example is [examples/application-example.yml](../examples/application-example.yml).

* [The file at a glance](#the-file-at-a-glance)
* [How to pass the configuration](#how-to-pass-the-configuration)
* [Top-level options](#top-level-options)
* [`source`: where the backup comes from](#source-where-the-backup-comes-from)
* [`targets`: which Postgres versions to restore into](#targets-which-postgres-versions-to-restore-into)
* [`checks`: what must be true after the restore](#checks-what-must-be-true-after-the-restore)
* [`notify`](#notify)
* [`metrics`](#metrics)
* [`docker`](#docker)

## The file at a glance

Everything lives under one `pg-restore-check:` key. Only `source` and `targets` are required.

```yaml
pg-restore-check:
  # --- how the tool runs -------------------------------------------------------------
  mode: run-once                # run-once (default): check once and exit | scheduled: keep running
  schedule: "0 0 3 * * *"       # scheduled mode only: Spring cron (6 fields), here every day at 03:00
  report-dir: ./reports         # where reports are written
  # keep-reports: 100            # delete older reports; 0 (default) keeps everything
  # allow-empty: true            # accept a backup without tables; by default it fails

  # --- where the backup comes from (required) ------------------------------------------
  source:
    type: local                 # local | sftp | s3 | http
    path: /var/backups/postgres #   ...the options depend on the type, see below
    pattern: "*.dump"
    max-age: 26h                # fail when the newest backup is older than this
    checksum-suffix: .sha256    # fail when the SHA-256 in <backup>.sha256 does not match

  # --- Postgres versions to restore into (required, at least one) --------------------------
  targets:
    - name: production
      image: postgres:16.4
    - name: upgrade-candidate   # several targets = one restore per version, one result each
      image: postgres:17

  # --- what must be true after the restore (optional) ---------------------------------------
  checks:
    - table: patients
      min-rows: 1000
    - foreign-keys: true

  # --- alerts (optional) --------------------------------------------------------------
  notify:
    google-chat-webhook-env: GCHAT_WEBHOOK

  # --- metrics (optional) -------------------------------------------------------------
  metrics:
    table-rows: [public.patients, public.visits]
```

Without any `checks` the run still proves that the backup is intact and **restores**, that the restored database
accepts a connection and that it has tables. The age of the backup is checked only when `source.max-age` is set.
Checks add "and it contains what it should".

Durations are written `30s`, `15m`, `26h`, `7d`; sizes `500MB`, `20GB`.

## How to pass the configuration

**A file.** Point Spring at it:

```bash
java -jar pg-restore-check.jar --spring.config.additional-location=file:./my-config.yml
```

In Docker mount the file and set `SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml`. The value must
point to a **file** (or a directory that contains `application.yml`); a directory holding only
`application-example.yml` is not loaded.

**Environment variables.** Every option can be set without a file: prefix `PG_RESTORE_CHECK_`, upper case, `.` and `-`
become `_`, list items get an index:

| In the file | As an environment variable |
|---|---|
| `mode: scheduled` | `PG_RESTORE_CHECK_MODE=scheduled` |
| `source.type: local` | `PG_RESTORE_CHECK_SOURCE_TYPE=local` |
| `source.max-age: 26h` | `PG_RESTORE_CHECK_SOURCE_MAX_AGE=26h` |
| `targets[0].image: postgres:16` | `PG_RESTORE_CHECK_TARGETS_0_IMAGE=postgres:16` |
| `checks[0].foreign-keys: true` | `PG_RESTORE_CHECK_CHECKS_0_FOREIGN_KEYS=true` |

**Secrets never go into the file.** Options whose name ends in `-from-env` (`password-from-env`,
`value-from-env`, `google-chat-webhook-env`, ...) hold the *name* of an environment variable; the secret itself is read
from that variable at run time and is never logged.

## Top-level options

| Option | Default | Meaning |
|---|---|---|
| `mode` | `run-once` | `run-once` checks once and exits with the result as exit code; `scheduled` keeps running, checks on a cron schedule and serves metrics |
| `schedule` | none | Spring cron expression with 6 fields (`second minute hour day month weekday`); required in `scheduled` mode |
| `schedule-zone` | system zone | time zone of the schedule, e.g. `Europe/Warsaw` |
| `run-on-startup` | `false` | `scheduled` mode: also run once right after start, so you see a result without waiting for the first cron tick (every restart then triggers a full restore) |
| `report-dir` | `./reports` | where reports and `history.json` are written (the Docker image uses `/reports`) |
| `keep-reports` | `0` | keep only this many of the newest reports (JSON and HTML) and delete older ones after every run; `0` keeps everything. `latest.*` and `history.json` are never deleted |
| `allow-empty` | `false` | accept a backup that restores into a database without any tables, or with empty tables only (see [below](#checks-what-must-be-true-after-the-restore)) |

### `web`: history of runs in the browser (scheduled mode)

An optional page with the recent runs, served by the same process that runs the checks. It reads the report
directory (`report-dir`); there is no database. Off by default. See [Reports](reporting.md#web-ui).

| Option | Default | Meaning |
|---|---|---|
| `web.enabled` | `false` | serve `/ui` (list of runs and one page per run) and `/api/runs` (JSON); needs `mode: scheduled` |
| `web.recent-runs` | `50` | how many runs the list shows (1 to 1000) |
| `web.auth.enabled` | `false` | require HTTP Basic authentication for the UI and the API (not for `/actuator`). Off by default |
| `web.auth.username`, `web.auth.password-from-env` | none | required when `web.auth.enabled` is `true`; the variable holds the password. If it is empty the application does not start. Setting them without `web.auth.enabled: true` is rejected, so that a login is never skipped by mistake |

Exit codes in `run-once` mode: `0` = OK, `1` = the run failed (the backup could not be fetched or restored, or a check
failed), `2` = the tool could not do its job (for example an invalid configuration).

## `source`: where the backup comes from

Common to all types:

| Option | Meaning |
|---|---|
| `type` | `local`, `sftp`, `s3` or `http`; may be left out for local files, required when any option of a remote source is set |
| `max-age` | fail when the backup is older than this (`26h`); no limit when unset |
| `checksum` | expected SHA-256 given directly |
| `checksum-suffix` | sidecar file next to the backup, e.g. `.sha256` (`local`, `sftp`, `s3`) |
| `checksum-url` | URL of a file holding the SHA-256 (any type; the way to do it for `http`) |

A checksum file may contain plain hex or `sha256sum` output. A mismatch is a failure and the backup is not restored.
Create the sidecar on the server with `sha256sum db.dump > db.dump.sha256`.

### `local`

The newest file in a directory. The file is used in place, read-only, and never modified or deleted.

| Option | Default | Meaning |
|---|---|---|
| `path` | `/backups` without `type`, else required | directory containing the backups (a network share works too) |
| `pattern` | `*` | file name filter: a glob (`*.dump`, `db-*.backup`), or `regex:<expression>` |

### `sftp`

The newest regular file in a remote directory.

| Option | Default | Meaning |
|---|---|---|
| `host`, `port` | required, `22` | server |
| `username` | required | account (use a dedicated, read-only one) |
| `remote-dir` | required | directory on the server |
| `pattern` | `*` | file name filter, as for `local` |
| `private-key-file-from-env` | | name of the variable holding the **path** of the private key file |
| `private-key-passphrase-from-env` | | name of the variable holding the key's passphrase |
| `password-from-env` | | name of the variable holding the password (instead of, or besides, the key) |
| `known-hosts-file` | required | `known_hosts` file used to verify the server's host key |
| `insecure-skip-host-key-check` | `false` | skip the host key check (a warning is logged; not recommended) |
| `max-size` | `50GB` | refuse larger files |
| `connect-timeout`, `response-timeout`, `download-timeout` | `10s`, `30s`, `2h` | |
| `max-retries` | `3` | retries after network errors (wrong credentials or an untrusted host key are not retried) |

### `s3`

The newest object under a prefix of an S3 or S3-compatible bucket (MinIO, Ceph, ...).

| Option | Default | Meaning |
|---|---|---|
| `bucket` | required | bucket name |
| `prefix` | empty | only objects under this key prefix |
| `pattern` | `*` | file name filter, as for `local` |
| `region` | from the AWS chain | e.g. `eu-central-1` |
| `endpoint` | AWS | URL of an S3-compatible store |
| `path-style-access` | `false` | usually `true` together with `endpoint` |

Credentials come from the standard AWS provider chain: `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY`, a profile, or an
instance/task role. Use a read-only key.

### `http`

One URL, downloaded over HTTPS.

| Option | Default | Meaning |
|---|---|---|
| `url` | required | the file; may contain `{date}` (see below). A presigned URL works as it is |
| `auth.header`, `auth.value-from-env` | `Authorization` | header sent with the request; the variable holds the whole value, e.g. `Bearer abc123`. Sent only to the origin of `url`, dropped on redirects elsewhere |
| `date-format`, `date-lookback-days` | `yyyy-MM-dd`, `1` | `{date}` becomes today; if that file does not exist yet, up to this many earlier days are tried |
| `allow-insecure-http` | `false` | allow plain `http://` (not recommended) |
| `max-size` | `50GB` | refuse larger files |
| `connect-timeout`, `response-timeout`, `download-timeout` | `10s`, `30s`, `2h` | |
| `max-retries` | `3` | interrupted downloads resume with a `Range` request |

`{date}` is replaced only in `url`, not in `checksum-url`. Tokens and query strings are never logged.

Downloaded backups (`sftp`, `s3`, `http`) are stored in a private temporary directory (`docker.work-dir`) and deleted
after the run, so that directory needs free space equal to the backup.

### Encrypted backups: `source.decryption`

Backups that were encrypted with [age](https://github.com/FiloSottile/age) before they were stored can be tested with
every source type. The backup is fetched as usual, decrypted into a private temporary directory, restored, and the
decrypted copy is deleted afterwards.

```yaml
pg-restore-check:
  source:
    type: local
    path: /backups
    pattern: "*.dump.age"
    decryption:
      identity-file-from-env: AGE_IDENTITY_FILE   # the variable holds the PATH of the identity file
```

| Option | Default | Meaning |
|---|---|---|
| `type` | `age` | the encryption tool (only `age` is supported) |
| `identity-file-from-env` | | name of the variable that holds the **path** of the age identity (private key) file |
| `identity-from-env` | | alternative: name of the variable that holds the **key itself** (`AGE-SECRET-KEY-1...`) |
| `command` | `age` | the `age` executable (the Docker image contains it; with the jar it must be in `PATH`) |
| `timeout` | `1h` | give up when decryption takes longer |

Set exactly one of `identity-file-from-env` and `identity-from-env`. The key is never read from the configuration file,
never logged and never part of an error message.

* The checksum (`checksum`, `checksum-suffix`, ...) belongs to the **stored, encrypted** file and is verified before
  decryption. The `sha256` in the report is the one of the decrypted dump.
* A key that does not match, or a file that is not an age file, makes the run `FAILED` with the message from age
  (for example `no identity matched any of the recipients`).
* The decrypted copy lives in `docker.work-dir`, which therefore needs free space equal to the backup.
* Files encrypted with a passphrase (instead of a key) are not supported: they need an interactive prompt.

### Physical backups and point-in-time recovery: `source.physical`

With this section the backup is not a logical dump but a base backup of the whole cluster. The tool unpacks it into a
throwaway container, replays the archived WAL and then runs the checks.

```yaml
pg-restore-check:
  source:
    type: local
    path: /backups
    pattern: "base-*.tar.gz"
    physical:
      wal-path: /wal-archive
      database: shop
      # user: postgres
      # target-time: "2026-12-23T09:30:00Z"
```

Take the backup as a single tar file:

```bash
pg_basebackup -Ft -z -X fetch -D - > base-$(date +%F).tar.gz
```

| Key | Default | Meaning |
|---|---|---|
| `wal-path` | required | directory with the archived WAL segments (what your `archive_command` writes), plain or `.gz` |
| `database` | required | database the checks run against |
| `user` | `postgres` | a superuser of the cluster |
| `target-time` | end of the archive | recover up to this instant; the run fails if the archive does not reach it |

* The target image needs the **same major version** and architecture as the source cluster.
* The base backup can come from any source type and can be age-encrypted. The WAL archive must be a local directory.
  With `docker.backup-transfer: copy` the segments written since the base backup started are copied into the container
  (the whole directory if the start cannot be read from the backup); `mount` copies nothing.
* Without `target-time`, a missing segment ends the recovery early without an error. A freshness check on a table that
  is written often catches this.
* So that the copy cannot reach production, archiving, replication, subscriptions and `shared_preload_libraries` are
  switched off. Add what your extensions need with `targets[].server-args`. Client authentication is replaced too.
* If `max_connections` and similar settings live outside the data directory (Debian packages), pass the source values
  in `targets[].server-args`; recovery refuses to start with lower ones.
* `restore-timeout` limits the whole recovery. `extensions`, `jobs` and `restore-args` are ignored.
* Not supported: clusters with tablespaces, incremental backups, pgBackRest and Barman repositories.

## `targets`: which Postgres versions to restore into

Every target is a Docker image that is started for the restore and removed afterwards. Each gets its own result.

```yaml
targets:
  - name: production            # shown in reports and metrics (defaults to the image)
    image: postgres:16.4        # full tag, or your own image (PostGIS, pgvector, ...)
    extensions: [pgcrypto]      # CREATE EXTENSION before restoring
    initdb-args: "--locale=pl_PL.UTF-8 --encoding=UTF8"
    server-args: ["-c", "shared_buffers=512MB"]
    startup-timeout: 2m
    restore-timeout: 2h
    shm-size: 1GB               # size of /dev/shm, default 256MB
    jobs: 4                     # pg_restore --jobs
    restore-args: ["--no-comments"]
  - name: upgrade-candidate
    image: postgres:17
```

Use the Postgres version you run in production, and a newer one to test an upgrade. The tool reads the server version
from the dump header and **warns when the dump comes from a newer major version than the target** (a logical dump does
not restore on an older server).

`pg_restore` runs inside the target container (so client and server versions always match) with
`--no-owner --no-privileges --exit-on-error`: missing roles do not matter, any real error fails the target.

`shm-size` limits `/dev/shm` in the target container, which Postgres uses for parallel queries and parallel index
builds. Docker's own default of 64 MB is often too small for larger tables, so the tool uses 256 MB. Raise it when a
restore or a check fails with `could not resize shared memory segment ... No space left on device`. It is a limit, not a
reservation: only what is used counts against the memory of the host. It also applies to physical backups.

Write it with a unit in capital letters, for example `512MB` or `2GB`. The short form of `docker run --shm-size`
(`512m`, `2g`) is not accepted, a number without a unit means bytes, and values below 1 MB are rejected.

Supported dump formats: `pg_dump -Fc` (custom, recommended), tar, and plain SQL (use `--no-owner` for plain dumps).

Any of them may also be gzip-compressed, for example the output of `pg_dump shop | gzip > shop.sql.gz`. No setting is
needed: gzip is recognised by the file content, not by the name (remember to let `source.pattern` match `*.gz`).

* The backup is unpacked into a private directory in `docker.work-dir`, restored, and the unpacked copy is deleted.
  The work directory therefore needs free space for the unpacked dump.
* `source.checksum` and the reported size and SHA-256 refer to the compressed file, as stored.
* For an encrypted backup (`shop.sql.gz.age`) the order is: decrypt, then unpack.
* The report shows the format as, for example, `PLAIN (gzip)`. A damaged or truncated gzip file fails the run.

`pg_dump -n public` (for example the schema chosen in pgAdmin) writes `CREATE SCHEMA public` into the archive, which a
fresh database already has. For custom and tar archives the tool skips just that one entry, so such backups restore
normally. For plain SQL dumps remove the statement or dump without `-n public`, otherwise the restore stops with
"schema public already exists".

Physical backups (`pg_basebackup`, WAL archives) are out of scope.

## `checks`: what must be true after the restore

`connectivity` always runs first. Two more things are verified without any configuration:

* **The dump is complete.** `psql` restores a cut off SQL file without an error, and `pg_restore` may do the same with a
  tar archive or never finish. A dump written by `pg_dump` or `pg_dumpall` that lacks its end marker is therefore `FAILED` and not
  restored. SQL files from other tools have no such marker and are not judged.
* **The database is not empty.** A backup of the wrong database restores perfectly, with nothing in it. A database
  without tables fails the check `contents`; one where all tables are empty (such as `pg_dump --schema-only`) gets a
  warning. Tables that belong to an extension (such as `spatial_ref_sys` of PostGIS) do not count. Set
  `allow-empty: true` at the top level if this is expected.

An SQL dump that selects its own database (`pg_dump --create`, `pg_dumpall`) puts its tables there and not into the
database that is checked. Its tables are found, counted and listed as `database.schema`, and the report has a warning,
but the entries under `checks` cannot see them. Use a dump made without `--create` to check such a database.

Each entry of the list may enable several checks:

```yaml
checks:
  - table: patients             # [schema.]table
    min-rows: 1000
    max-rows: 5000000
    max-drop-percent: 20        # vs. the previous successful run (history.json in report-dir)
  - table: visits
    freshness-column: visited_at   # the newest value must be younger than freshness-max-age
    freshness-max-age: 48h
  - name: recent visits
    sql: "select count(*) from visits where visited_at > now() - interval '7 days'"
    expect: "> 0"               # > >= < <= = != or a plain value; first column of the first row
  - foreign-keys: true          # no orphaned rows for any foreign key
    indexes: [idx_visits_patient]
    constraints: [visits_patient_id_fkey]
```

| Option | Meaning |
|---|---|
| `table` | `[schema.]table`; together with the options below |
| `min-rows`, `max-rows` | allowed row count range |
| `max-drop-percent` | fail when the table has shrunk by more than this since the last successful run |
| `freshness-column`, `freshness-max-age` | the newest value of the column must be younger than the age |
| `sql`, `expect` | your own query and the expected value of its first column |
| `foreign-keys: true` | anti-join over every foreign key |
| `indexes`, `constraints` | names that must exist |
| `name` | label in the report |

Custom checks: implement `Check` and register a `CheckProvider` bean.

## `notify`

| Option | Default | Meaning |
|---|---|---|
| `google-chat-webhook-env` | none | name of the variable holding the Google Chat webhook URL |
| `slack-webhook-env` | none | name of the variable holding the Slack webhook URL |
| `webhook.url-env` | none | name of the variable holding the URL that receives the JSON report |
| `webhook.authorization-env` | none | name of the variable holding the value of the `Authorization` header |
| `webhook.allow-insecure-http` | `false` | send to a plain `http://` URL too; the report and the token are then unencrypted |
| `email.host` | required | SMTP server |
| `email.port` | by `security` | 587, 465 or 25 |
| `email.security` | `starttls` | `starttls`, `tls` or `none` |
| `email.username`, `email.password-from-env` | none | SMTP login; the second names the variable with the password |
| `email.from`, `email.to` | required | sender and recipients |
| `on-success` | `false` | also notify about successful runs (failures are always sent) |

## `metrics`

Optional, `scheduled` mode only (see [Prometheus metrics](reporting.md#prometheus-metrics)).

| Option | Default | Meaning |
|---|---|---|
| `table-rows` | none | tables whose row count is exposed as `pg_restore_check_table_rows{target,table}`, written as `schema.table` (a bare name means `public`) |

The list is explicit on purpose: a database can have thousands of tables, and every table would add a time series per
target.

## `docker`

Usually not needed.

| Option | Default | Meaning |
|---|---|---|
| `host` | `DOCKER_HOST` | Docker daemon address |
| `network` | `none` | network of the database container: `none` (reached through `docker exec`; the image needs `bash`, `dd` and a `postgres` user, as the official images have) or `bridge` (Docker's default network) |
| `connect-mode` | `auto` | used with `network: bridge` only: `published-port`, `container-ip`, or `auto` (published port on a host, container IP when the tool itself runs in Docker) |
| `backup-transfer` | `copy` | how the backup gets into the throwaway container: `copy` (through the Docker API, limited by the target's `restore-timeout`) or `mount` (read-only bind mount) |
| `work-dir` | system temp dir | where downloaded, decrypted and unpacked backups are stored |
| `stale-container-age` | `1h` | leftovers of a crashed run older than this are removed at the next run |
| `pull-timeout`, `check-timeout` | `15m`, `5m` | image pull and per-check limits |
