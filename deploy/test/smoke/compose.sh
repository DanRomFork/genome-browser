#!/usr/bin/env bash
# B1.3: the Compose stack comes up healthy on localhost; the cli profile runs.
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
export DB_PASSWORD=smoke API_PORT=18080
dc() { docker compose -p gb-smoke -f deploy/compose.yaml "$@"; }
trap 'rm -f "${empty_env:-}"; dc --profile cli down -v >/dev/null 2>&1 || true' EXIT

# No password: compose must refuse and name the variable.
# An empty --env-file keeps a developer's deploy/.env out of this check.
empty_env="$(mktemp ./.smoke-env.XXXXXX)"  # relative: native Windows docker cannot read Git Bash /tmp
out="$( (unset DB_PASSWORD; dc --env-file "$empty_env" config 2>&1) )" && fail "compose accepted a missing DB_PASSWORD"
grep -q DB_PASSWORD <<<"$out" || fail "missing-password error does not mention DB_PASSWORD: $out"
rm -f "$empty_env"

mkdir -p data
dc --profile cli build -q
dc up -d --wait --wait-timeout 180

for s in api postgres; do
  cid="$(dc ps -q "$s")"
  [ -n "$cid" ] || fail "$s not running"
  [ "$(docker inspect -f '{{.State.Health.Status}}' "$cid")" = healthy ] || fail "$s not healthy"
done

[ "$(curl -fsS "http://127.0.0.1:$API_PORT/api/v1/health")" = '{"status":"ok"}' ] || fail "health"

# Published only on loopback.
hosts="$(docker inspect -f '{{range $p, $b := .NetworkSettings.Ports}}{{range $b}}{{.HostIp}} {{end}}{{end}}' "$(dc ps -q api)")"
[ -n "$hosts" ] || fail "api publishes no port"
for h in $hosts; do [ "$h" = 127.0.0.1 ] || fail "api port bound to '$h', not 127.0.0.1"; done

dc run --rm -T cli genome-browser --help >/dev/null || fail "cli run"
dc run --rm -T cli bash -c 'cat < /dev/null > /dev/tcp/postgres/5432' || fail "cli cannot reach postgres"

echo "compose: OK"
