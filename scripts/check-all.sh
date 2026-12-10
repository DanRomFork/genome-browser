#!/usr/bin/env bash
# Runs the same jobs as CI (.github/workflows/ci.yml).
# Usage: scripts/check-all.sh [backend|frontend|fixtures|images|e2e|audit|all]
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
  npm run check:bundle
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

e2e() {
  cd "$root/frontend"
  if [ ! -d node_modules ] || [ -n "${CI:-}" ]; then
    npm ci
  fi
  local projects="${E2E_PROJECTS:-chromium}" p deps=""
  [ -z "${CI:-}" ] || deps="--with-deps"
  for p in $projects; do
    # Headless chromium needs only the shell build; full chromium is for --headed/--ui.
    # The install is a no-op when the browser is already present.
    if [ "$p" = chromium ]; then
      npx playwright install $deps --only-shell chromium
    else
      npx playwright install $deps "$p"
    fi
  done
  for p in $projects; do
    npx playwright test --project="$p"
  done
}

audit() {
  (cd "$root/frontend" && npm audit --audit-level=high)
  (cd "$root/deploy/cli/jbrowse" && npm audit --omit=dev --audit-level=high)
}

run_job() {
  echo
  echo "=== check-all: $1 ==="
  ( "$1" )
}

case "${1:-all}" in
  backend | frontend | fixtures | images | e2e | audit) run_job "$1" ;;
  all)
    run_job backend
    run_job frontend
    run_job fixtures
    ;;
  *)
    echo "usage: $0 [backend|frontend|fixtures|images|e2e|audit|all]" >&2
    exit 2
    ;;
esac

echo
echo "check-all: OK"
