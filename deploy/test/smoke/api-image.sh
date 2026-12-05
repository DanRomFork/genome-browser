#!/usr/bin/env bash
# B1.1: the API image builds, runs as non-root, fails fast on bad config, serves /health
# against Postgres, stops promptly, ships no test jars and stays under the size budget.
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
img=genome-browser-api:smoke
sfx=$$-$RANDOM
net=gb-smoke-net-$sfx pg=gb-smoke-pg-$sfx api=gb-smoke-api-$sfx
max_size_mb=600 max_stop_s=8 deadline_s=90
cleanup() { docker rm -f "$api" "$pg" >/dev/null 2>&1 || true; docker network rm "$net" >/dev/null 2>&1 || true; }
trap cleanup EXIT

# Poll "$@" until it succeeds or deadline_s passes.
wait_for() {
  local end=$((SECONDS + deadline_s))
  until "$@" >/dev/null 2>&1; do
    [ "$SECONDS" -lt "$end" ] || return 1
    sleep 1
  done
}

echo "api-image: build"
docker build -q -f deploy/api/Dockerfile -t "$img" . >/dev/null || fail "image build failed"

uid="$(docker run --rm --entrypoint id "$img" -u)"
[ "$uid" != 0 ] || fail "runs as root (uid $uid)"

size_mb=$(( $(docker image inspect "$img" --format '{{.Size}}') / 1000000 ))
[ "$size_mb" -le "$max_size_mb" ] || fail "image is ${size_mb} MB, budget ${max_size_mb} MB"
echo "api-image: size ${size_mb} MB"

libs="$(docker run --rm --entrypoint ls "$img" /opt/genome-browser/lib)" || fail "cannot list lib dir"
[ -n "$libs" ] || fail "lib dir is empty"
if bad="$(grep -iE 'testkit|testcontainers|munit' <<<"$libs")"; then fail "test jars in image: $bad"; fi

# Missing DB_PASSWORD: the JVM starts and exits non-zero with a config error.
if out="$(docker run --rm "$img" 2>&1)"; then fail "started without DB_PASSWORD"; fi
grep -q "Invalid configuration" <<<"$out" || fail "no config error: $out"

echo "api-image: health against postgres"
docker network create "$net" >/dev/null
docker run -d --name "$pg" --network "$net" -e POSTGRES_USER=genome_browser \
  -e POSTGRES_PASSWORD=smoke -e POSTGRES_DB=genome_browser postgres:18.7-trixie >/dev/null
# pg_isready can pass during the init-time temporary server; require a real query.
wait_for docker exec "$pg" psql -U genome_browser -d genome_browser -tAc 'select 1' || fail "postgres not ready"

docker run -d --name "$api" --network "$net" -e "DB_URL=jdbc:postgresql://$pg:5432/genome_browser" \
  -e DB_PASSWORD=smoke "$img" >/dev/null
body=""
end=$((SECONDS + deadline_s))
while :; do
  if body="$(docker exec "$api" curl -fsS http://localhost:8080/api/v1/health 2>/dev/null)"; then break; fi
  body=""
  [ "$(docker inspect -f '{{.State.Running}}' "$api")" = true ] || { docker logs "$api" >&2; fail "api container exited early"; }
  [ "$SECONDS" -lt "$end" ] || { docker logs "$api" >&2; fail "health not ready within ${deadline_s}s"; }
  sleep 1
done
[ "$body" = '{"status":"ok"}' ] || { docker logs "$api" >&2; fail "health body: $body"; }

# Graceful stop: SIGTERM must reach the JVM, so docker stop returns well before its 10 s kill.
t0=$SECONDS
docker stop -t 10 "$api" >/dev/null
stop_s=$((SECONDS - t0))
[ "$stop_s" -le "$max_stop_s" ] || fail "docker stop took ${stop_s}s (> ${max_stop_s}s): SIGTERM not handled"
echo "api-image: stop ${stop_s}s"
echo "api-image: OK"
