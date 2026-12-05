#!/usr/bin/env bash
# B2.6: deploy/test/*.bats run against import.sh inside the CLI image's test target.
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
img=genome-browser-cli:smoke-test

echo "import-bats: build"
docker build -q -f deploy/cli/Dockerfile --target test -t "$img" . >/dev/null || fail "test image build failed"

# Docker Desktop on Windows wants a Windows path for bind mounts; Linux uses the path as is.
winpath() { local m; if m="$(cd "$1" && pwd -W 2>/dev/null)"; then echo "$m"; else echo "$1"; fi; }
fixtures="$(winpath "$root/test/fixtures/tiny")"
tests="$(winpath "$root/deploy/test")"
[ -d "$root/test/fixtures/tiny/genomes" ] || fail "fixtures missing"

echo "import-bats: run"
# Everything writes inside the container (tests use BATS_TEST_TMPDIR); mounts are read-only.
docker run --rm -v "$fixtures:/fixtures:ro" -v "$tests:/tests:ro" "$img" \
  bats --print-output-on-failure /tests/import-files.bats || fail "bats failed"
echo "import-bats: OK"
