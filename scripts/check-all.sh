#!/usr/bin/env bash
# Runs the same jobs as CI (.github/workflows/ci.yml).
# Usage: scripts/check-all.sh [backend|frontend|fixtures|images|all]
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

find_sbt() {
  if command -v sbt >/dev/null 2>&1; then
    echo sbt
  elif [ -x "/c/Program Files (x86)/sbt/bin/sbt" ]; then
    echo "/c/Program Files (x86)/sbt/bin/sbt"
  else
    echo "sbt not found" >&2
    return 1
  fi
}

backend() {
  local sbt
  sbt="$(find_sbt)"
  (cd "$root/backend" && "$sbt" -batch check)
}

frontend() {
  cd "$root/frontend"
  if [ ! -d node_modules ] || [ -n "${CI:-}" ]; then
    npm ci
  fi
  npm run lint:api
  npm run lint
  npm run format:check
  npm run typecheck
  npm test
  npm run build
}

fixtures() {
  node --test "test/fixtures/*.test.mjs"
}

images() {
  local t
  for t in deploy/test/smoke/[!_]*.sh; do
    [ -e "$t" ] || continue
    bash "$t"
  done
}

run_job() {
  echo
  echo "=== check-all: $1 ==="
  ( "$1" )
}

case "${1:-all}" in
  backend | frontend | fixtures | images) run_job "$1" ;;
  all)
    run_job backend
    run_job frontend
    run_job fixtures
    ;;
  *)
    echo "usage: $0 [backend|frontend|fixtures|images|all]" >&2
    exit 2
    ;;
esac

echo
echo "check-all: OK"
