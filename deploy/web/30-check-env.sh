#!/bin/sh
# Runs from the nginx image's /docker-entrypoint.d before nginx starts: refuse a value
# that would render a malformed Strict-Transport-Security header.
set -eu
case "${HSTS_MAX_AGE:-}" in
  '' | *[!0-9]*)
    echo "30-check-env.sh: HSTS_MAX_AGE must be a whole number of seconds, got '${HSTS_MAX_AGE:-}'" >&2
    exit 1
    ;;
esac
