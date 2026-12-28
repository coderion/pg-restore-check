# Examples

Back to the [README](../README.md) · [Configuration](configuration.md) · [Reports and metrics](reporting.md)

Ready-to-copy commands for every backup source, each for **Linux / WSL** and **Windows (PowerShell)**. The very
simplest case (one backup file in the current directory, no config file) is in the [README](../README.md#quick-start);
start there. Everything here uses a config file, which is what you want for real use.

* [Before you start](#before-you-start)
* [Docker on Windows and Linux](#docker-on-windows-and-linux)
* [1. Local directory](#1-local-directory)
* [2. SFTP](#2-sftp)
* [3. S3 / MinIO](#3-s3--minio)
* [4. HTTP(S)](#4-https)
* [Running continuously (scheduled mode)](#running-continuously-scheduled-mode)
* [Without Docker: the jar](#without-docker-the-jar)
* [Try it with the bundled sample dump](#try-it-with-the-bundled-sample-dump)

All hosts, buckets and tokens are fictional: replace them with your own.

## Before you start

You need Docker running. The image `coderion/pg-restore-check` is pulled from
[Docker Hub](https://hub.docker.com/r/coderion/pg-restore-check) on the first run.

Every example restores the backup into `postgres:16.4` and runs a few checks. The container's **exit code** is the
result: `0` = OK, `1` = the backup or a check failed, `2` = configuration or environment error. Reports are written
to `reports/` (open `reports/latest.html`). The options of the config files are explained in
[Configuration](configuration.md).

## Docker on Windows and Linux

The tool runs in a container but starts the Postgres container through the **host's** Docker daemon. By default it
copies the backup into that container, so mount your backups wherever you like, for example `-v /var/backups:/backups:ro`.
The copy takes as much space in Docker's storage as the backup (on top of the restored database).

For large backups you can avoid the copy with `PG_RESTORE_CHECK_DOCKER_BACKUP_TRANSFER=mount`. The host's daemon then
bind-mounts the files, so every path the tool uses must have the **same name inside the tool's container**. The examples
below are written this way and work with both settings.

* **Linux and WSL**: mount a folder at its own path: `-v /var/backups/postgres:/var/backups/postgres:ro`.
* **Windows** (Docker Desktop, Linux containers): Docker Desktop understands `/c/Users/...` as `C:\Users\...`, so mount
  each Windows folder at its `/c/...` path: `-v "C:/Backups/pg:/c/Backups/pg:ro"`. The Windows examples below compute
  that path for you with `$posix`.

`docker.work-dir` (set with `PG_RESTORE_CHECK_DOCKER_WORK_DIR`) is a scratch folder for downloaded, decrypted and
unpacked backups. With `mount` it must follow the same rule.

> **Security warning.** Mounting `/var/run/docker.sock` gives the tool, and anything that can exploit it,
> root-equivalent control of the host. Run it on a dedicated host or VM, never expose the metrics port publicly, and
> prefer a rootless Docker daemon or a socket proxy that allows only container create/start/exec/remove and copying files into a container.

## 1. Local directory

The newest file in a directory that matches `pattern`, e.g. nightly dumps copied to `/var/backups/postgres`. The files
are used in place and never modified. Save as `local-config.yml`:

```yaml
pg-restore-check:
  source:
    type: local
    path: /var/backups/postgres     # on Windows: /c/Backups/pg (see below)
    pattern: "*.dump"               # glob, or regex:<expression>
    checksum-suffix: .sha256        # optional: db.dump.sha256 next to db.dump
    max-age: 26h                    # optional: fail when the newest backup is older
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
mkdir -p reports
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /var/backups/postgres:/var/backups/postgres:ro \
  -v "$PWD/reports:/reports" \
  -v "$PWD/local-config.yml:/config/application.yml:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  coderion/pg-restore-check
```

**Windows (PowerShell)**: backups in `C:\Backups\pg`, so `path: /c/Backups/pg` in the config.

```powershell
$root = (Get-Location).Path -replace '\\','/'
New-Item -ItemType Directory -Force reports | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "C:/Backups/pg:/c/Backups/pg:ro" `
  -v "${root}/reports:/reports" `
  -v "${root}/local-config.yml:/config/application.yml:ro" `
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml `
  coderion/pg-restore-check
```

## 2. SFTP

The newest regular file in a remote directory is downloaded into the work directory, verified and restored. The
server's host key is checked against a `known_hosts` file, so nobody can hand the tool a doctored backup. The private
key (or password) is read from an environment variable and never logged. Save as `sftp-config.yml`:

```yaml
pg-restore-check:
  source:
    type: sftp
    host: backup.example.com
    # port: 22
    username: restore-check
    remote-dir: /backups/postgres
    pattern: "*.dump"
    private-key-file-from-env: SFTP_KEY_FILE        # the variable holds the PATH of the key file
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
fingerprint. Symbolic links on the server are skipped.

## 3. S3 / MinIO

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

On an EC2 instance or in ECS/EKS use the instance or task role instead of keys.

## 4. HTTP(S)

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

## 5. Encrypted backups (age)

Encryption works with every source; the example uses a local directory. First create a key pair **once** and keep the
private key away from the machine that makes the backups:

```bash
age-keygen -o backup-key.txt          # prints the public key (age1...); backup-key.txt is the private key
```

The backup job encrypts with the **public** key, straight from `pg_dump`, so no unencrypted file is written:

```bash
pg_dump -Fc mydb | age -r age1yourpublickeyhere -o /srv/backups/mydb-$(date +%F).dump.age
```

Save as `age-config.yml`:

```yaml
pg-restore-check:
  source:
    type: local
    path: /backups
    pattern: "*.dump.age"
    max-age: 26h
    decryption:
      identity-file-from-env: AGE_IDENTITY_FILE     # the variable holds the PATH of the private key file
  targets:
    - name: production
      image: postgres:16.4
  checks:
    - table: patients
      min-rows: 1000
    - foreign-keys: true
```

The decrypted copy is written to the work directory for the duration of the run (with `mount`, see
[Docker on Windows and Linux](#docker-on-windows-and-linux)).

**Linux / WSL**

```bash
mkdir -p reports /var/tmp/pg-restore-check
docker run --rm \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v /srv/backups:/backups:ro \
  -v /var/tmp/pg-restore-check:/var/tmp/pg-restore-check \
  -v "$PWD/reports:/reports" \
  -v "$PWD/age-config.yml:/config/application.yml:ro" \
  -v "$PWD/backup-key.txt:/config/backup-key.txt:ro" \
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml \
  -e PG_RESTORE_CHECK_DOCKER_WORK_DIR=/var/tmp/pg-restore-check \
  -e AGE_IDENTITY_FILE=/config/backup-key.txt \
  coderion/pg-restore-check
```

**Windows (PowerShell)**

```powershell
$root  = (Get-Location).Path -replace '\\','/'
$posix = '/' + $root.Substring(0,1).ToLower() + $root.Substring(2)
New-Item -ItemType Directory -Force reports, work | Out-Null

docker run --rm `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v "${root}/backups:/backups:ro" `
  -v "${root}/work:${posix}/work" `
  -v "${root}/reports:/reports" `
  -v "${root}/age-config.yml:/config/application.yml:ro" `
  -v "${root}/backup-key.txt:/config/backup-key.txt:ro" `
  -e SPRING_CONFIG_ADDITIONAL_LOCATION=file:/config/application.yml `
  -e "PG_RESTORE_CHECK_DOCKER_WORK_DIR=${posix}/work" `
  -e AGE_IDENTITY_FILE=/config/backup-key.txt `
  coderion/pg-restore-check
```

If the key is kept in a secret store, pass the key itself instead of a file: `identity-from-env: AGE_IDENTITY` and
`-e AGE_IDENTITY` (with the variable set in your shell). A wrong key ends the run with status `FAILED`; the report
shows the message from age.

## Running continuously (scheduled mode)

Any example above can run continuously instead: a cron schedule and Prometheus metrics on
`127.0.0.1:8080/actuator/prometheus`. Replace `docker run --rm` with
`docker run -d --name pg-restore-check --restart unless-stopped -p 127.0.0.1:8080:8080`, append
`--pg-restore-check.mode=scheduled` after the image name, and set a schedule in the config file (`schedule: "0 0 3 * * *"`)
or with `-e PG_RESTORE_CHECK_SCHEDULE="0 0 3 * * *"`. Add `-e PG_RESTORE_CHECK_RUN_ON_STARTUP=true` to run once
right away. See [Reports and metrics](reporting.md) for the metrics.

With Docker Compose, adapt [docker-compose.yml](../docker-compose.yml) (config file, source, paths) and run
`BACKUP_TOKEN=... docker compose up -d`.

## Without Docker: the jar

Needs Java 21 and a reachable Docker daemon (for the Postgres containers). Build once, then pass the config file:

```bash
mvn -DskipTests package
java -jar target/pg-restore-check-*.jar --spring.config.additional-location=file:./local-config.yml
```

Paths are then ordinary host paths (no mapping needed). Add `--pg-restore-check.mode=scheduled` for continuous mode.

## Try it with the bundled sample dump

[`examples/sample-backup/`](../examples/sample-backup) contains a small fictional dump (`sample.dump`, custom format,
Postgres 16, 1200 patients, 3000 visits) with its SHA-256 sidecar and `application-sample.yml` to restore it into
Postgres 16 and 17. `generate.sh` rebuilds the dump from `seed.sql`. Expected result: both targets restore, 8 checks
pass for each, exit code 0, `reports/latest.json` has status `OK`.

**Linux / WSL**, from the repository root:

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

**Windows (PowerShell)**, from the repository root:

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

**Java (any OS)**:

```bash
java -jar target/pg-restore-check-*.jar --spring.config.additional-location=file:examples/sample-backup/application-sample.yml
```

In Git Bash the Docker commands work with `MSYS_NO_PATHCONV=1` set and the folders given as `C:/...:/c/...` pairs.
