# Sourced by the smoke scripts. Run from anywhere; works in Git Bash and on Linux.
set -euo pipefail
# Git Bash: keep container paths like /data unconverted.
export MSYS_NO_PATHCONV=1
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$root"
if command -v docker >/dev/null 2>&1; then
  docker() { command docker "$@"; }
elif [ -x "/c/Program Files/Docker/Docker/resources/bin/docker" ]; then
  docker() { "/c/Program Files/Docker/Docker/resources/bin/docker" "$@"; }
else
  echo "docker not found" >&2; exit 1
fi
fail() { echo "FAIL: $*" >&2; exit 1; }
