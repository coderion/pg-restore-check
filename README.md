<p align="center">
  <img src="docs/logo.svg" alt="pg-restore-check logo" width="120">
</p>

<p align="center">
  <img src="docs/pg-restore-check-story.gif" alt="an admin makes backups, production goes down, every restore fails, then pg-restore-check proves the backups work" width="720">
</p>

# pg-restore-check

Automatically restore your PostgreSQL backups in a throwaway Docker container and verify they actually work.

[![build](https://github.com/coderion/pg-restore-check/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/coderion/pg-restore-check/actions/workflows/build.yml)
[![Docker image version](https://img.shields.io/docker/v/coderion/pg-restore-check?sort=semver&label=version)](https://hub.docker.com/r/coderion/pg-restore-check/tags)
[![Docker pulls](https://img.shields.io/docker/pulls/coderion/pg-restore-check)](https://hub.docker.com/r/coderion/pg-restore-check)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

> Untested backups are just hopes.

Looking for a similar tool for MongoDB? See [mongo-restore-check](https://github.com/coderion/mongo-restore-check).

A backup job that exits with code 0 proves very little: the file may be truncated, stale, impossible to restore on the
Postgres version you run, or restorable but missing last week's data. `pg-restore-check` restores the backup into a
fresh Postgres container, runs checks, and tells you the result (exit code, HTML/JSON report, metrics, alerts), so you
find out today instead of during the outage.

## Why not your own cron script?

`pg_restore` into a scratch database from cron is a good start, and for one small database it may be enough. The work
is in everything around that line, which `pg-restore-check` already does:

* a fresh Postgres container for every run, in the versions you choose, removed afterwards also when the run fails,
* picking the newest backup from a directory, SFTP, S3/MinIO or HTTP(S), checking its age and SHA-256 and decrypting
  [age](docs/configuration.md#encrypted-backups-sourcedecryption) files,
* checking the data, not only the exit code: row counts and drops since the previous run, foreign keys, indexes, your
  own SQL,
* telling you about it: exit code, HTML/JSON reports, Prometheus metrics (including the time of the last success, so
  you can alert when checks stop running), alerts by Google Chat, Slack, e-mail or webhook, and a web UI with the history.

## Quick start

Check that **one backup file in the current directory** restores. You need Docker (running) and nothing else.

Want to see the output first? This is the HTML report for the bundled sample dump (full files:
[HTML](docs/samples/report.html), [JSON](docs/samples/report.json)):

<p align="center">
  <a href="docs/report-screenshot.png"><img src="docs/report-screenshot.png" alt="HTML report with status OK: backup details, restore results for PostgreSQL 16 and 17, and a table of passed checks" width="720"></a>
</p>

**1. Go to the folder with your backup and run the check.** The image
[`coderion/pg-restore-check`](https://hub.docker.com/r/coderion/pg-restore-check) is pulled from Docker Hub on the
first run. Replace `mydb.backup` with the file name and `postgres:16` with the Postgres version you run in production.

*Linux / WSL*

```bash
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:/backups:ro" \
  -v "$PWD/reports:/reports" \
  -e PG_RESTORE_CHECK_SOURCE_PATTERN=mydb.backup \
  -e PG_RESTORE_CHECK_TARGETS_0_IMAGE=postgres:16 \
  coderion/pg-restore-check
```

*Windows (PowerShell)*

```powershell
docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${PWD}:/backups:ro" `
  -v "${PWD}/reports:/reports" `
  -e PG_RESTORE_CHECK_SOURCE_PATTERN=mydb.backup `
  -e PG_RESTORE_CHECK_TARGETS_0_IMAGE=postgres:16 `
  coderion/pg-restore-check
```

Without `PG_RESTORE_CHECK_SOURCE_PATTERN` the newest file in the folder is checked, **whatever it is**: leave it out
only when the folder holds nothing but backups (a newer `.sha256` or notes file would be restored, and fail).

These commands need version 1.7.0 or newer. Docker keeps using an image it already has, so update it with
`docker pull coderion/pg-restore-check`. Older versions also need `PG_RESTORE_CHECK_SOURCE_TYPE=local` and
`PG_RESTORE_CHECK_SOURCE_PATH=/backups`.

**2. Read the result.**

* The last log line says `finished with status OK` (or `FAILED`).
* The exit code is the result: `0` = OK, `1` = the run failed (the backup could not be fetched, is too old or does not
  match its checksum, it does not restore, a check failed, or a target could not be started, for example because of a
  mistyped image tag), `2` = the tool could not do its job (for example an invalid configuration, or it cannot reach
  Docker). Show it with `echo $?` (Linux) or `$LASTEXITCODE` (PowerShell). If `docker run`
  itself fails, the code is Docker's own.
* Open `reports/latest.html` in a browser: status, restore time, checks and a list of tables with row counts. The
  same data for scripts is in `reports/latest.json`.

Good to know:

* The first run downloads the `postgres` image, which can take a few minutes.
* Your backup is mounted read-only and never modified. The Postgres container and all temporary files are removed
  afterwards, also after a failure.
* Supported dumps: `pg_dump -Fc` (custom, recommended), tar and plain SQL.
* With nothing else configured the check proves that the backup is complete, restores, and contains tables. To
  also check that it contains the right data (row counts, foreign keys, your own SQL), see
  [Configuration](docs/configuration.md#checks-what-must-be-true-after-the-restore).
* On Linux the files in `reports/` belong to root (the container's user).

## Next steps

| I want to... | Read |
|---|---|
| use a config file, check data (row counts, SQL, foreign keys), restore into several Postgres versions | [docs/configuration.md](docs/configuration.md) |
| fetch the backup from a local directory, SFTP, S3/MinIO or HTTP(S), on Linux and Windows | [docs/examples.md](docs/examples.md) |
| run it continuously on a schedule, with Prometheus metrics and alerts | [docs/examples.md](docs/examples.md#running-continuously-scheduled-mode), [docs/reporting.md](docs/reporting.md) |
| try it without a backup of my own | [docs/examples.md](docs/examples.md#try-it-with-the-bundled-sample-dump) |

## How it works

1. **Select** the newest backup from the configured source and download it to an owner-only temporary file
   (local files are used in place and never modified).
2. **Verify** SHA-256 (if configured) and age.
3. Read the dump header to detect the format and the **version of the server that produced it**.
4. For every target: start `postgres:<tag>` **without any network** (by default) and with a random password, copy the backup into it (or bind-mount it read-only), run
   `pg_restore` (or `psql` for plain SQL) **inside the container**, so client and server versions always match, and
   measure the time.
5. Run the **checks** over JDBC, which reaches the database through `docker exec`. If a restore or a check needs the
   network, set [`docker.network: bridge`](docs/configuration.md) to switch it on.
6. Remove container, volumes and temporary files, and write the **report**, update **metrics** and send a
   **notification**.

Containers are labelled `pl.coderion.pg-restore-check`; leftovers of a crashed run are removed at the start of the
next run.

## Security warning

The tool starts containers through the Docker API. Mounting `/var/run/docker.sock` gives the process (and anything
that can exploit it) **root-equivalent control of the host**. Run it on a dedicated host or VM, never expose the
metrics port publicly, and prefer a rootless Docker daemon or a socket proxy that only allows container
create/start/exec/remove and copying files if you can. Secrets (passwords, tokens, keys) are passed as environment variables and never
logged. See [SECURITY.md](SECURITY.md).

## Known limitations

* The Docker daemon must be reachable; Windows containers are not supported.
* Downloaded backups need free disk space equal to their size. The backup is also copied into the container, which
  needs the same space in Docker's storage; `docker.backup-transfer: mount` avoids that copy.
* A gzip-compressed dump (for example `shop.sql.gz`) is unpacked into `docker.work-dir` for the run, which needs free
  space for the unpacked file. Other compressors (zstd, bzip2, xz) and ZIP archives are not supported.
* Row counts use exact `count(*)`, which can be slow on very large tables.
* `--no-owner --no-privileges` means ownership and grants are not verified.
* Only one run executes at a time per process; several processes sharing a Docker daemon can see each other's
  containers as "stale" if `stale-container-age` is set very low.
* Health of the *source database* is not checked, only that the backup restores and looks right.

## Roadmap

* Encrypted backups with GPG (age is supported, see [docs/configuration.md](docs/configuration.md#encrypted-backups-sourcedecryption)).
* Physical backups: WAL archives outside a local directory, pgBackRest and Barman repositories, tablespaces (a
  `pg_basebackup` tar with a local WAL directory is supported, see
  [docs/configuration.md](docs/configuration.md#physical-backups-and-point-in-time-recovery-sourcephysical)).
* Prometheus textfile/pushgateway output for run-once mode.
* Sampling-based row counts for huge tables; more built-in checks (sequence values, checksums per table).

## Compatibility

From 1.0.0 the project follows [Semantic Versioning](https://semver.org). A change that breaks any of these needs a
new major version:

* configuration keys and their meaning ([docs/configuration.md](docs/configuration.md)),
* exit codes of `run-once`,
* names and values of the Prometheus metrics,
* fields of the JSON report,
* the `/api` endpoints of the web UI.

Minor versions may add options, metrics and JSON fields, so ignore fields you do not know. The HTML pages, log
messages and `history.json` are not covered.

## Development

```bash
mvn test      # fast unit tests (no Docker needed, except WireMock needs loopback networking)
mvn verify    # + integration tests with real Postgres and MinIO containers (needs Docker)
```

See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md). Licensed under the
[Apache License 2.0](LICENSE).
