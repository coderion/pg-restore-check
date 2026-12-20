#!/usr/bin/env sh
# Regenerates sample.dump (custom format) and sample.dump.sha256 using a throwaway Postgres container.
# Usage: ./generate.sh [postgres-image]   (default: postgres:16.4)
set -eu
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: do not rewrite /tmp paths
IMAGE="${1:-postgres:16.4}"
DIR="$(cd "$(dirname "$0")" && pwd)"
HOSTDIR="$(cygpath -m "$DIR" 2>/dev/null || echo "$DIR")"   # native path for docker cp on Windows
NAME="pg-restore-check-sample-$$"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=sample-only -e POSTGRES_DB=sample "$IMAGE" >/dev/null
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
until docker exec "$NAME" pg_isready -h 127.0.0.1 -U postgres -d sample >/dev/null 2>&1; do sleep 1; done
sleep 2
docker cp "$HOSTDIR/seed.sql" "$NAME:/tmp/seed.sql"
docker exec "$NAME" psql -h 127.0.0.1 -U postgres -d sample -v ON_ERROR_STOP=1 -q -f /tmp/seed.sql
docker exec "$NAME" pg_dump -h 127.0.0.1 -U postgres -d sample -Fc -f /tmp/sample.dump
docker cp "$NAME:/tmp/sample.dump" "$HOSTDIR/sample.dump"
(cd "$DIR" && sha256sum sample.dump > sample.dump.sha256)
echo "Wrote $DIR/sample.dump"
