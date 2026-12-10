#!/bin/sh
# Runs from the nginx image's /docker-entrypoint.d before nginx starts.
# Uses a mounted tls.crt/tls.key (e.g. from mkcert), else a throwaway self-signed certificate.
set -eu
umask 077

dir=/run/tls
mkdir -p "$dir"

if [ -f /etc/nginx/certs/tls.crt ] && [ -f /etc/nginx/certs/tls.key ]; then
  cp /etc/nginx/certs/tls.crt "$dir/tls.crt"
  cp /etc/nginx/certs/tls.key "$dir/tls.key"
  echo "40-tls-cert.sh: using the mounted certificate from /etc/nginx/certs"
else
  if [ -f /etc/nginx/certs/tls.crt ] || [ -f /etc/nginx/certs/tls.key ]; then
    echo "40-tls-cert.sh: WARNING: only one of tls.crt and tls.key is mounted in /etc/nginx/certs; both are needed (rename mkcert's localhost+2.pem and localhost+2-key.pem). Falling back to a self-signed certificate." >&2
  fi
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 365 \
    -subj "/CN=localhost" \
    -addext "subjectAltName=DNS:localhost,IP:127.0.0.1,IP:::1" \
    -keyout "$dir/tls.key" -out "$dir/tls.crt" 2>/dev/null
  echo "40-tls-cert.sh: generated a self-signed certificate for localhost (365 days)"
fi

chmod 600 "$dir/tls.key"
