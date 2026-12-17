#!/usr/bin/env bash
# F5.4: deploy/demo.sh against a fake docker. Needs no Docker.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
fail() { echo "FAIL: $*" >&2; exit 1; }
# The caller's stack settings must not leak into the script under test.
unset DB_PASSWORD WEB_PORT API_PORT COMPOSE_PROJECT_NAME SITE_URL ALLOWED_ORIGINS

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
tmp="$(cd "$tmp" && pwd)"
bin="$tmp/bin"
mkdir -p "$bin"
cat > "$bin/docker" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$FAKE_LOG"
# The -f file must exist relative to the working directory. The expected calls below also pin the relative path:
# Windows docker cannot open an absolute Git Bash path (/c/...) under MSYS_NO_PATHCONV, and a fake cannot show that.
if [ "${1:-}" = compose ] && [ "${2:-}" = -f ] && [ ! -f "${3:-}" ]; then
  echo "fake docker: compose file not found: ${3:-}" >&2
  exit 14
fi
if [ "${1:-}" = compose ] && [ "${2:-}" = version ]; then
  [ -z "${FAKE_NO_COMPOSE:-}" ] || exit 1
  exit 0
fi
case " $* " in
  *" import.sh "*)
    n=$(( $(cat "$FAKE_COUNT" 2>/dev/null || echo 0) + 1 ))
    echo "$n" > "$FAKE_COUNT"
    if [ "$n" = "${FAKE_FAIL_IMPORT:-0}" ]; then exit 3; fi ;;
  *" seed-demo"*) exit "${FAKE_SEED_RC:-0}" ;;
esac
exit 0
FAKE
chmod +x "$bin/docker"
export FAKE_LOG="$tmp/log" FAKE_COUNT="$tmp/count"

# Fresh root with a copy of the script and the example env.
newroot() {
  rm -rf "$tmp/r"
  mkdir -p "$tmp/r/deploy"
  cp "$here/deploy/demo.sh" "$here/deploy/.env.example" "$tmp/r/deploy/"
  : > "$tmp/r/deploy/compose.yaml"
  root="$tmp/r"
  : > "$FAKE_LOG"; rm -f "$FAKE_COUNT"
  unset FAKE_NO_COMPOSE FAKE_FAIL_IMPORT FAKE_SEED_RC
}
demo() { PATH="$bin:$PATH" bash "$root/deploy/demo.sh" "$@" >"$tmp/out" 2>"$tmp/err"; }
# Runs demo, stores its exit code in rc.
run() { rc=0; demo "$@" || rc=$?; }
want_rc() { [ "$rc" = "$1" ] || fail "$2: exit $rc, wanted $1 ($(cat "$tmp/err"))"; }
dc="compose -f deploy/compose.yaml"
culex="$dc run --rm cli import.sh --annotation-release 100 GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal"
aedes="$dc run --rm cli import.sh --annotation-release RS_2024_01 GCF_035046485.1_AalbF5"

# start
newroot
run start; want_rc 0 "start"
env="$tmp/r/deploy/.env"
[ -f "$env" ] || fail "start did not create deploy/.env"
pw="$(sed -n 's/^DB_PASSWORD=//p' "$env")"
[[ "$pw" =~ ^[0-9a-f]{48}$ ]] || fail "DB_PASSWORD is not 48 hex chars: '$pw'"
diff <(grep -v '^DB_PASSWORD=' "$env") <(grep -v '^DB_PASSWORD=' "$tmp/r/deploy/.env.example") >/dev/null \
  || fail ".env differs from .env.example beyond DB_PASSWORD"
[ "$(wc -l < "$env")" = "$(wc -l < "$tmp/r/deploy/.env.example")" ] || fail ".env line count differs"
[ -d "$tmp/r/data" ] || fail "data/ not created"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s\n%s' "compose version" "$dc --profile cli build" "$dc up -d --wait")" ] \
  || fail "unexpected docker calls: $(cat "$FAKE_LOG")"
grep -qE ' -p |--project-name' "$FAKE_LOG" && fail "start passed -p"
cp "$env" "$tmp/env.first"
: > "$FAKE_LOG"
run start; want_rc 0 "second start"
cmp -s "$env" "$tmp/env.first" || fail "second start changed .env"

# An existing .env with a password is left alone.
newroot
printf 'DB_PASSWORD=mine\nWEB_PORT=1234\n' > "$tmp/r/deploy/.env"
run start; want_rc 0 "start with existing .env"
[ "$(cat "$tmp/r/deploy/.env")" = "$(printf 'DB_PASSWORD=mine\nWEB_PORT=1234')" ] || fail "existing .env was modified"
grep -q 'https://localhost:1234' "$tmp/out" || fail "start did not print the WEB_PORT URL"

# An existing .env with an empty password and none in the environment is an error.
newroot
printf 'DB_PASSWORD=\n' > "$tmp/r/deploy/.env"
run start; want_rc 1 "empty DB_PASSWORD"
grep -q 'build' "$FAKE_LOG" && fail "built despite empty DB_PASSWORD"

# ... but the environment can supply it.
DB_PASSWORD=x run start; want_rc 0 "DB_PASSWORD from environment"

# import
newroot
run import; want_rc 0 "import"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s\n%s' "compose version" "$culex" "$aedes")" ] \
  || fail "import calls: $(cat "$FAKE_LOG")"
newroot
run import all; want_rc 0 "import all"
[ "$(sed -n '2p;3p' "$FAKE_LOG")" = "$(printf '%s\n%s' "$culex" "$aedes")" ] || fail "import all calls"
newroot
run import culex; want_rc 0 "import culex"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s' "compose version" "$culex")" ] || fail "import culex calls: $(cat "$FAKE_LOG")"
newroot
run import aedes; want_rc 0 "import aedes"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s' "compose version" "$aedes")" ] || fail "import aedes calls: $(cat "$FAKE_LOG")"
newroot
run import nope; want_rc 2 "import nope"
[ ! -s "$FAKE_LOG" ] || fail "import nope called docker: $(cat "$FAKE_LOG")"
grep -q '^usage:' "$tmp/err" || fail "no usage line for import nope"
run import culex aedes; want_rc 2 "import with two names"
[ ! -s "$FAKE_LOG" ] || fail "import with two names called docker"
newroot
FAKE_FAIL_IMPORT=1 run import; want_rc 3 "failing first import"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s' "compose version" "$culex")" ] || fail "second import ran after a failure: $(cat "$FAKE_LOG")"
newroot
FAKE_FAIL_IMPORT=2 run import; want_rc 3 "failing second import"
[ "$(grep -c 'import.sh' "$FAKE_LOG")" = 2 ] || fail "failing second import: wrong number of calls"

# seed
newroot
run seed; want_rc 0 "seed"
[ "$(cat "$FAKE_LOG")" = "$(printf '%s\n%s' "compose version" "$dc run --rm cli genome-browser seed-demo")" ] \
  || fail "seed calls: $(cat "$FAKE_LOG")"
newroot
FAKE_SEED_RC=4 run seed; want_rc 4 "seed exit code pass-through"
run seed extra; want_rc 2 "seed with an argument"

# usage and Docker checks
newroot
run; want_rc 2 "no arguments"
grep -q '^usage:' "$tmp/err" || fail "no usage line without arguments"
run bogus; want_rc 2 "unknown command"
[ ! -s "$FAKE_LOG" ] || fail "usage errors called docker"
for c in "start" "import" "seed"; do
  newroot
  FAKE_NO_COMPOSE=1 run $c; want_rc 1 "$c without compose"
  grep -q 'Compose v2' "$tmp/err" || fail "$c: no Compose v2 message"
done
[ ! -f "$tmp/r/deploy/.env" ] || fail ".env created although Docker is missing"

echo "demo-script smoke: ok"
