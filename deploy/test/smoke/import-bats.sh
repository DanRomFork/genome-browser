#!/usr/bin/env bash
# B2.6/B2.7: deploy/test/*.bats run against import.sh inside the CLI image's test target, with a Postgres sidecar for registration.
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
img=genome-browser-cli:smoke-test
pg_image=postgres:18.7-trixie
suffix="$$-$RANDOM"
net="gb-import-bats-$suffix"
pg="gb-import-bats-pg-$suffix"
pw="bats-$RANDOM$RANDOM"

cleanup() {
  docker rm -f "$pg" >/dev/null 2>&1 || true
  docker network rm "$net" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "import-bats: build"
docker build -q -f deploy/cli/Dockerfile --target test -t "$img" . >/dev/null || fail "test image build failed"

# Docker Desktop on Windows wants a Windows path for bind mounts; Linux uses the path as is.
winpath() { local m; if m="$(cd "$1" && pwd -W 2>/dev/null)"; then echo "$m"; else echo "$1"; fi; }
fixtures="$(winpath "$root/test/fixtures/tiny")"
tests="$(winpath "$root/deploy/test")"
[ -d "$root/test/fixtures/tiny/genomes" ] || fail "fixtures missing"

echo "import-bats: start postgres"
docker network create "$net" >/dev/null || fail "could not create network"
docker run -d --name "$pg" --network "$net" -e POSTGRES_USER=gb -e POSTGRES_PASSWORD="$pw" -e POSTGRES_DB=postgres "$pg_image" >/dev/null \
  || fail "could not start postgres"
# Ready only when a real query works over TCP: the entrypoint's init-time server listens on the
# unix socket only, so a TCP query succeeds only once the final server is up. Within a deadline.
deadline=$((SECONDS + 90))
until [ "$(docker exec "$pg" psql -h 127.0.0.1 -U gb -d postgres -qAt -c 'select 1' 2>/dev/null)" = 1 ]; do
  [ "$SECONDS" -lt "$deadline" ] || { docker logs "$pg" >&2 || true; fail "postgres not ready after 90s"; }
  sleep 1
done

echo "import-bats: run"
# Everything writes inside the container (tests use BATS_TEST_TMPDIR); mounts are read-only.
docker run --rm --network "$net" \
  -e DB_URL="jdbc:postgresql://$pg:5432/postgres" -e DB_USER=gb -e DB_PASSWORD="$pw" \
  -e PGURI="postgresql://gb:$pw@$pg:5432/postgres" \
  -v "$fixtures:/fixtures:ro" -v "$tests:/tests:ro" "$img" \
  bats --print-output-on-failure /tests/import-files.bats /tests/import-register.bats || fail "bats failed"
echo "import-bats: OK"
