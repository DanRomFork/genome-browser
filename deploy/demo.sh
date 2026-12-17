#!/usr/bin/env bash
# Runs the demo with three commands: start, import, seed. See the root README.md.
# Usage: deploy/demo.sh start | import [culex|aedes|all] | seed
set -Eeuo pipefail
export MSYS_NO_PATHCONV=1

usage_text="usage: deploy/demo.sh start | import [culex|aedes|all] | seed"
usage() { echo "$usage_text" >&2; exit 2; }
die() { echo "demo: error: $*" >&2; exit 1; }

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
# Relative to $root (cd above): an absolute /c/... path reaches Windows docker unconverted under MSYS_NO_PATHCONV.
compose=(docker compose -f deploy/compose.yaml)

# Looks up KEY in deploy/.env (last uncommented assignment wins).
env_file_value() {
  [ -f "$root/deploy/.env" ] || return 0
  sed -n "s/^$1=//p" "$root/deploy/.env" | tail -n 1
}

# Pinned import arguments: <approx download> <annotation release> <NCBI directory>
import_args() {
  case "$1" in
    culex) echo "about 165 MB|100|GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal" ;;
    aedes) echo "about 430 MB|RS_2024_01|GCF_035046485.1_AalbF5" ;;
  esac
}

cmd="${1:-}"
[ $# -ge 1 ] || usage
case "$cmd" in
  start|seed) [ $# -eq 1 ] || usage ;;
  import)
    [ $# -le 2 ] || usage
    case "${2:-all}" in
      culex) names=(culex) ;;
      aedes) names=(aedes) ;;
      all) names=(culex aedes) ;;
      *) usage ;;
    esac ;;
  *) usage ;;
esac

docker compose version >/dev/null 2>&1 || die "Docker with Compose v2 is required"

case "$cmd" in
  start)
    if [ ! -f deploy/.env ]; then
      password="$(od -An -tx1 -N24 /dev/urandom | tr -d ' \n')"
      (
        umask 077
        sed "s/^DB_PASSWORD=.*/DB_PASSWORD=$password/" deploy/.env.example > deploy/.env
      )
      echo "demo: created deploy/.env with a random database password"
    fi
    if [ -z "${DB_PASSWORD:-}" ] && [ -z "$(env_file_value DB_PASSWORD)" ]; then
      die "DB_PASSWORD is empty: set it in deploy/.env or the environment"
    fi
    mkdir -p data
    if [ "$(uname -s)" = Linux ] && [ "$(id -u)" != 1000 ]; then
      chmod a+w data
      echo "demo: made ./data writable by everyone, because the containers run as uid 1000"
    fi
    "${compose[@]}" --profile cli build
    "${compose[@]}" up -d --wait
    web_port="${WEB_PORT:-$(env_file_value WEB_PORT)}"
    echo "demo: the stack is up at https://localhost${web_port:+:$web_port}"
    echo "demo: next: deploy/demo.sh import"
    ;;
  import)
    for name in "${names[@]}"; do
      IFS='|' read -r size release dir <<< "$(import_args "$name")"
      echo "demo: importing $name ($size to download; files already in ./data are only registered)"
      rc=0
      "${compose[@]}" run --rm cli import.sh --annotation-release "$release" "$dir" || rc=$?
      [ "$rc" = 0 ] || exit "$rc"
    done
    echo "demo: next: deploy/demo.sh seed"
    ;;
  seed)
    rc=0
    "${compose[@]}" run --rm cli genome-browser seed-demo || rc=$?
    [ "$rc" = 0 ] || exit "$rc"
    echo "demo: open the site, pick a genome in the Genome dropdown and click a marker on the Comments track"
    echo "demo: to sign up:  docker compose -f deploy/compose.yaml run --rm cli genome-browser invite create --email you@example.com"
    echo "demo: to sign in as a demo user:  docker compose -f deploy/compose.yaml run --rm cli genome-browser reset-link create --email <name>@demo.test"
    ;;
esac
