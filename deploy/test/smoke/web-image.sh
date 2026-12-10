#!/usr/bin/env bash
# F0.2: the web image builds; nginx config is valid; HTTPS works with the generated or a mounted
# certificate; SPA fallback, /assets, /data (ranges, no compression) and the /api proxy behave.
# Runs on its own network with no published fixed ports. Extended in F0.3 (headers, limits).
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
img=genome-browser-web:smoke
sfx=$$-$RANDOM
net=gb-smoke-web-net-$sfx
web=gb-smoke-web-$sfx stub=gb-smoke-web-api-$sfx
deadline_s=60
made=()
cleanup() {
  local c
  for c in "${made[@]}"; do docker rm -fv "$c" >/dev/null 2>&1 || true; done
  docker network rm "$net" >/dev/null 2>&1 || true
}
trap cleanup EXIT

# new_web NAME [docker create args...]: create a web container (alias-free) on the test network.
new_web() {
  local n=$1; shift
  made+=("$n")
  docker create --name "$n" --network "$net" "$@" "$img" >/dev/null
}
wait_web() {
  local n=$1 end=$((SECONDS + deadline_s))
  docker start "$n" >/dev/null
  until docker exec "$n" curl -fsSk -o /dev/null https://localhost/ >/dev/null 2>&1; do
    [ "$(docker inspect -f '{{.State.Running}}' "$n")" = true ] || { docker logs "$n" >&2; fail "$n exited early"; }
    [ "$SECONDS" -lt "$end" ] || { docker logs "$n" >&2; fail "$n not serving within ${deadline_s}s"; }
    sleep 1
  done
}
# Run curl inside the web container against its own https://localhost, trusting nothing (-k).
c() { docker exec "$web" curl -sk "$@"; }
# status PATH [curl args]
status() { local p=$1; shift; c -o /dev/null -w '%{http_code}' "$@" "https://localhost$p"; }
# headers PATH [curl args]: response headers, CRs stripped, names lower-cased.
headers() { local p=$1; shift; c -o /dev/null -D - "$@" "https://localhost$p" | tr -d '\r' | tr 'A-Z' 'a-z' | sed -E 's/^([^:]+):/\1:/'; }
hdr() { grep -i "^$1:" <<<"$2" | head -1 | sed -E "s/^[^:]+: *//"; }
expect_status() {
  local want=$1 got; got="$(status "${@:2}")"
  [ "$got" = "$want" ] || fail "${*:2}: expected HTTP $want, got $got"
}

echo "web-image: build"
docker build -q -f deploy/web/Dockerfile -t "$img" . >/dev/null || fail "image build failed"
docker network create "$net" >/dev/null

echo "web-image: starts while the api is down"
new_web "$web" --tmpfs /srv/data -p 127.0.0.1::443
wait_web "$web"
docker exec "$web" nginx -t >/dev/null 2>&1 || fail "nginx -t failed"
expect_status 502 /api/v1/health
expect_status 200 /

echo "web-image: generated certificate"
grep -q "generated a self-signed certificate" <<<"$(docker logs "$web" 2>&1)" || fail "log does not say a certificate was generated"
docker exec "$web" cat /run/tls/tls.crt >/dev/null || fail "no /run/tls/tls.crt"
san="$(docker exec "$web" openssl x509 -in /run/tls/tls.crt -noout -ext subjectAltName | tr -d '\r')"
for s in "DNS:localhost" "IP Address:127.0.0.1" "IP Address:0:0:0:0:0:0:0:1"; do
  grep -qF "$s" <<<"$san" || fail "certificate SAN lacks $s: $san"
done
# Verified (not -k) connections by name and by IPv4 address, trusting only the generated certificate.
for h in localhost 127.0.0.1; do
  docker exec "$web" curl -fsS --cacert /run/tls/tls.crt -o /dev/null "https://$h/" || fail "verified https://$h/ failed"
done
[ "$(docker exec "$web" stat -c %a /run/tls/tls.key)" = 600 ] || fail "private key is not mode 600"
[ -z "$(docker exec "$web" find /run/tls -type f -perm /077)" ] || fail "a file under /run/tls is group/world accessible"
# Valid for about a year (365 days).
docker exec "$web" openssl x509 -in /run/tls/tls.crt -noout -checkend $((360 * 86400)) >/dev/null || fail "certificate expires within 360 days"
if docker exec "$web" openssl x509 -in /run/tls/tls.crt -noout -checkend $((366 * 86400)) >/dev/null; then fail "certificate valid for more than 366 days"; fi
if grep -q WARNING <<<"$(docker logs "$web" 2>&1)"; then fail "warning logged with no certificate mounted"; fi
[ "$(c -o /dev/null -w '%{http_version}' https://localhost/)" = 2 ] || fail "HTTP/2 not negotiated"
# Not reachable over plain HTTP.
if docker exec "$web" curl -fsS -o /dev/null --max-time 3 http://localhost/ >/dev/null 2>&1; then fail "port 80 answers"; fi
# Published on loopback.
port="$(docker port "$web" 443/tcp | head -1)"
case "$port" in 127.0.0.1:*) ;; *) fail "published as '$port'" ;; esac
curl -fsSk "https://$port/" >/dev/null || fail "not reachable from the host on $port"

echo "web-image: server header and env"
h="$(headers /)"
[ "$(hdr server "$h")" = nginx ] || fail "Server header: '$(hdr server "$h")' (want bare nginx)"
[ "$(docker exec "$web" printenv HSTS_MAX_AGE)" = 31536000 ] || fail "HSTS_MAX_AGE default is not 31536000"

echo "web-image: SPA, assets, data"
[ "$(status /)" = 200 ] || fail "/ not 200"
grep -q 'text/html' <<<"$h" || fail "/ not html: $h"
[ "$(hdr cache-control "$h")" = no-cache ] || fail "/ Cache-Control: '$(hdr cache-control "$h")'"
root_body="$(c https://localhost/)"
grep -qi '<div id="root"' <<<"$root_body" || fail "/ is not the SPA index.html"
deep_status="$(status /t/some/deep/link)"
[ "$deep_status" = 200 ] || fail "deep link status $deep_status"
[ "$(c https://localhost/t/some/deep/link)" = "$root_body" ] || fail "deep link did not fall back to index.html"
dh="$(headers /t/some/deep/link)"
[ "$(hdr cache-control "$dh")" = no-cache ] || fail "deep link Cache-Control: '$(hdr cache-control "$dh")'"

asset="$(docker exec "$web" sh -c 'cd /usr/share/nginx/html/assets && ls *.js | head -1')"
[ -n "$asset" ] || fail "no built js asset in the image"
expect_status 200 "/assets/$asset"
ah="$(headers "/assets/$asset")"
grep -qE 'content-type: (text|application)/javascript' <<<"$ah" || fail "asset content type: $ah"
gh="$(headers "/assets/$asset" -H 'Accept-Encoding: gzip')"
[ "$(hdr content-encoding "$gh")" = gzip ] || fail "asset not gzipped: $gh"
grep -qi 'accept-encoding' <<<"$(hdr vary "$gh")" || fail "gzipped asset lacks Vary: Accept-Encoding: $gh"
expect_status 404 /assets/missing.js
[ -z "$(c https://localhost/assets/missing.js | grep -i 'id="root"' || true)" ] || fail "/assets/missing.js fell back to the SPA"
expect_status 404 /data/missing
expect_status 404 /data/acc/missing.bin
[ -z "$(c https://localhost/data/missing | grep -i 'id="root"' || true)" ] || fail "/data/missing fell back to the SPA"

docker exec "$web" sh -c 'mkdir -p /srv/data/acc && head -c 5000 /dev/urandom > /srv/data/acc/f.bin \
  && cp /srv/data/acc/f.bin /srv/data/acc/f.fna.gz && yes ACGTACGTACGT | head -c 20000 > /srv/data/acc/f.fna.gz.fai'
expect_status 200 /data/acc/f.bin
dh="$(headers /data/acc/f.bin)"
grep -qi '^content-type: application/octet-stream' <<<"$dh" || fail "data content type: $dh"
[ "$(hdr accept-ranges "$dh")" = bytes ] || fail "no Accept-Ranges: bytes: $dh"
[ "$(hdr content-length "$dh")" = 5000 ] || fail "data Content-Length: $dh"
# No directory listing.
expect_status 404 /data/
expect_status 404 /data/acc/
# Range request, even when the client offers gzip.
rh="$(headers /data/acc/f.bin -H 'Range: bytes=10-19' -H 'Accept-Encoding: gzip')"
head -1 <<<"$rh" | grep -q ' 206' || fail "range not 206: $rh"
[ "$(hdr content-range "$rh")" = "bytes 10-19/5000" ] || fail "Content-Range: $rh"
[ -z "$(hdr content-encoding "$rh")" ] || fail "ranged data has Content-Encoding: $rh"
want="$(docker exec "$web" sh -c 'dd if=/srv/data/acc/f.bin bs=1 skip=10 count=10 2>/dev/null | od -An -tx1' | tr -d ' \r\n')"
got="$(c -H 'Range: bytes=10-19' -H 'Accept-Encoding: gzip' https://localhost/data/acc/f.bin | od -An -tx1 | tr -d ' \r\n')"
[ -n "$want" ] && [ "$want" = "$got" ] || fail "range body mismatch ($want vs $got)"
for f in f.fna.gz f.fna.gz.fai; do
  fh="$(headers "/data/acc/$f" -H 'Accept-Encoding: gzip')"
  [ -z "$(hdr content-encoding "$fh")" ] || fail "$f served with Content-Encoding: $fh"
done
[ "$(c -H 'Accept-Encoding: gzip' -o /dev/null -w '%{size_download}' https://localhost/data/acc/f.fna.gz.fai)" = 20000 ] \
  || fail "data file not served as stored"

echo "web-image: api proxy"
docker run -d --name "$stub" --network "$net" --network-alias api --entrypoint sh nginx:1.30.9-alpine3.24 -c '
cat > /etc/nginx/conf.d/default.conf <<"CONF"
server {
  listen 8080;
  default_type text/plain;
  location / { return 200 "host=$host xff=$http_x_forwarded_for xfp=$http_x_forwarded_proto uri=$request_uri\n"; }
}
CONF
exec nginx -g "daemon off;"' >/dev/null
made+=("$stub")
end=$((SECONDS + deadline_s))
until docker exec "$stub" wget -qO- http://127.0.0.1:8080/ >/dev/null 2>&1; do
  [ "$SECONDS" -lt "$end" ] || fail "stub api not ready"; sleep 1
done
# The web container was started before the api existed: it must pick the api up (resolver valid=10s).
end=$((SECONDS + 30)); body=""
until body="$(c -fS -H 'X-Forwarded-For: 1.2.3.4' -H 'X-Forwarded-Proto: http' https://localhost/api/v1/health 2>/dev/null)"; do
  [ "$SECONDS" -lt "$end" ] || fail "web did not reach the api that started after it"; sleep 1
done
grep -q '^host=localhost ' <<<"$body" || fail "Host not forwarded: $body"
# X-Forwarded-For is the client address only; a client-supplied value is not trusted.
xff="$(sed -E 's/.* xff=([^ ]*) .*/\1/' <<<"$body")"
grep -qE '^[0-9a-f.:]+$' <<<"$xff" || fail "X-Forwarded-For is not a single client address: $body"
if grep -q '1\.2\.3\.4' <<<"$body"; then fail "client-supplied X-Forwarded-For was forwarded: $body"; fi
grep -q ' xfp=https ' <<<"$body" || fail "X-Forwarded-Proto not forced to https: $body"
grep -q 'uri=/api/v1/health$' <<<"$body" || fail "path altered: $body"
expect_status 200 /api/v1/health

echo "web-image: security headers, cache, limits"
csp="default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self' data:; worker-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"
# rawheaders PATH [curl args]: response headers with case kept, CRs stripped (container NAME in $target).
target=$web
rawheaders() { local p=$1; shift; docker exec "$target" curl -sk -o /dev/null -D - "$@" "https://localhost$p" | tr -d '\r'; }
rhdr() { grep -i "^$1:" <<<"$2" | head -1 | sed -E 's/^[^:]+: *//'; }
rcount() { { grep -ci "^$1:" <<<"$2" || true; } | head -1; }
# check_sec LABEL HEADERS HSTS_VALUE: the four security headers exactly once, nothing leaking the stack.
check_sec() {
  local l=$1 h=$2 want=$3 n
  for n in content-security-policy strict-transport-security x-content-type-options referrer-policy; do
    [ "$(rcount $n "$h")" = 1 ] || fail "$l: header $n appears $(rcount $n "$h") times: $h"
  done
  [ "$(rhdr content-security-policy "$h")" = "$csp" ] || fail "$l: CSP differs: $(rhdr content-security-policy "$h")"
  [ "$(rhdr strict-transport-security "$h")" = "max-age=$want" ] || fail "$l: HSTS: $(rhdr strict-transport-security "$h")"
  [ "$(rhdr x-content-type-options "$h")" = nosniff ] || fail "$l: X-Content-Type-Options: $h"
  [ "$(rhdr referrer-policy "$h")" = no-referrer ] || fail "$l: Referrer-Policy: $h"
  [ -z "$(rhdr x-powered-by "$h")" ] || fail "$l: X-Powered-By present: $h"
  [ "$(rhdr server "$h")" = nginx ] || fail "$l: Server header: '$(rhdr server "$h")'"
}
immutable="public, max-age=31536000, immutable"
# expect_resp LABEL PATH STATUS CACHE_CONTROL(or "-" for absent) [curl args]
expect_resp() {
  local l=$1 p=$2 st=$3 cc=$4 h; shift 4
  h="$(rawheaders "$p" "$@")"
  head -1 <<<"$h" | grep -q " $st" || fail "$l ($p): expected $st: $(head -1 <<<"$h")"
  check_sec "$l" "$h" 31536000
  if [ "$cc" = - ]; then
    [ -z "$(rhdr cache-control "$h")" ] || fail "$l ($p): Cache-Control on a $st: $(rhdr cache-control "$h")"
  else
    [ "$(rhdr cache-control "$h")" = "$cc" ] || fail "$l ($p): Cache-Control '$(rhdr cache-control "$h")' (want '$cc')"
  fi
}
docker exec "$web" sh -c 'mkdir -p /srv/data/acc/.hidden && echo x > /srv/data/.x && echo x > /srv/data/.import.lock \
  && echo x > /srv/data/acc/.hidden/f'
expect_resp "root" / 200 no-cache
expect_resp "deep link" /t/some/deep/link 200 no-cache
expect_resp "asset" "/assets/$asset" 200 "$immutable"
expect_resp "data file" /data/acc/f.bin 200 "$immutable"
expect_resp "data range" /data/acc/f.bin 206 "$immutable" -H 'Range: bytes=0-9'
expect_resp "missing asset" /assets/missing.js 404 -
expect_resp "missing data" /data/missing 404 -
expect_resp "data dir" /data/acc/ 404 -
expect_resp "dot-file" /data/.x 404 -
expect_resp "import lock" /data/.import.lock 404 -
expect_resp "hidden dir" /data/acc/.hidden/f 404 -
expect_resp "encoded dot-file" /data/%2Ex 404 -
expect_resp "encoded dot-dir" /data/acc/%2Ehidden/f 404 -
expect_resp "proxied api" /api/v1/health 200 -
expect_resp "proxied api (gzip client)" /api/v1/health 200 - -H 'Accept-Encoding: gzip'
# A dot-file's existence must not be revealed: same status and body as a missing file in /data/.
[ "$(c https://localhost/data/.x)" = "$(c https://localhost/data/nothing-here)" ] || fail "dot-file 404 body differs from a plain 404"
# Real files stay reachable next to the dot rule (a dot inside a name is fine).
docker exec "$web" sh -c 'echo ok > /srv/data/acc/a.b.txt'
expect_status 200 /data/acc/a.b.txt

# Body limit: 128k on /api/. 413 carries the headers; ~100 KiB reaches the api.
docker exec "$web" sh -c 'head -c 132096 /dev/zero | tr "\0" a > /tmp/big; head -c 102400 /dev/zero | tr "\0" a > /tmp/mid'
[ "$(status /api/v1/echo -X POST --data-binary @/tmp/big -H 'Content-Type: application/json')" = 413 ] || fail "129 KiB POST not 413"
[ "$(status /api/v1/echo -X POST --data-binary @/tmp/mid -H 'Content-Type: application/json')" = 200 ] || fail "100 KiB POST not forwarded"
check_sec "413" "$(rawheaders /api/v1/echo -X POST --data-binary @/tmp/big)" 31536000

# Login throttle: 10 per minute per IP, burst 10. Fifteen rapid POSTs: the stub answers 200 until the burst is spent.
codes=""
for i in $(seq 15); do
  # Both spellings share one budget: alone, neither would reach 429 in 15 alternating requests.
  p=/api/v1/login; [ $((i % 2)) = 0 ] && p=/api/v1/login/
  codes="$codes $(status "$p" -X POST -H 'Content-Type: application/json' -d '{}')"
done
grep -q 429 <<<"$codes" || fail "no 429 in 15 rapid logins:$codes"
grep -q 200 <<<"$codes" || fail "login never reached the api:$codes"
# Shut out now: capture a 429 with headers and body.
lh="$(docker exec "$web" curl -sk -o /tmp/l429 -D - -X POST -H 'Content-Type: application/json' -d '{}' https://localhost/api/v1/login | tr -d '\r')"
head -1 <<<"$lh" | grep -q ' 429' || fail "login not 429 after the burst: $lh"
grep -qi '^content-type: application/json' <<<"$lh" || fail "429 not application/json: $lh"
ra="$(rhdr retry-after "$lh")"
grep -qE '^[0-9]+$' <<<"$ra" || fail "Retry-After not an integer: '$ra'"
check_sec "429" "$lh" 31536000
[ -z "$(rhdr cache-control "$lh")" ] || fail "429 carries Cache-Control"
lbody="$(docker exec "$web" cat /tmp/l429)"
# Body must be an ApiError (closed object; code from the spec's ErrorCode enum).
codes_enum="$(awk '/^    ErrorCode:/{f=1} f&&/^        - /{print $2} f&&/^    [A-Za-z]/&&!/ErrorCode/{exit}' api/openapi.yaml | tr '\n' ' ')"
grep -qw rate_limited <<<"$codes_enum" || fail "rate_limited not in ErrorCode enum ($codes_enum)"
docker run --rm -i -e ENUM="$codes_enum" node:24.21.0-trixie-slim node -e '
const b = JSON.parse(require("fs").readFileSync(0, "utf8")), same = (o, k) => JSON.stringify(Object.keys(o).sort()) === JSON.stringify(k)
if (!same(b, ["error"]) || !same(b.error, ["code", "message"]) || typeof b.error.message !== "string" || !b.error.message ||
    !process.env.ENUM.split(" ").includes(b.error.code) || b.error.code !== "rate_limited") process.exit(1)' <<<"$lbody" \
  || fail "429 body is not an ApiError: $lbody"
# The trailing-slash spelling is throttled too; lookalike paths go to the plain proxy.
[ "$(status /api/v1/login/ -X POST -d '{}')" = 429 ] || fail "POST /api/v1/login/ not throttled"
for p in /api/v1/loginx /api/v1/login/x; do
  for _ in $(seq 15); do
    [ "$(status "$p" -X POST -d '{}')" = 200 ] || fail "$p was throttled or failed"
  done
done
# The throttle is for login only: other /api/ paths are unaffected.
for _ in $(seq 25); do
  [ "$(status /api/v1/health)" = 200 ] || fail "/api/v1/health throttled"
done
[ "$(status /api/v1/echo -X POST -d '{}')" = 200 ] || fail "non-login POST throttled"

echo "web-image: api down"
docker stop -t 2 "$stub" >/dev/null
# nginx keeps the old address up to 10 s (resolver valid=10s): requests in that window time out (504, connect timeout 5s)
# before the name stops resolving and /api/ turns into 502. Bound: 10 s cache + one 5 s connect timeout.
end=$((SECONDS + 20)); last=""
until [ "$last" = 502 ]; do
h="$(rawheaders /api/v1/health --max-time 8 || true)"  last="$(head -1 <<<"$h" | awk '{print $2}')"  # Failure responses carry the security headers too.  case "$last" in 502|504) check_sec "api down ($last)" "$h" 31536000 ;; esac
  [ "$last" = 502 ] || { [ "$SECONDS" -lt "$end" ] || fail "/api/ answers $last with the api stopped (want 502 within ~15 s)"; sleep 1; }
done
expect_status 200 /
expect_status 200 /t/x
# An nginx-generated 400 (a Host with a space is rejected by nginx itself) carries the headers too.
bh="$(rawheaders / -H 'Host: bad host')"
head -1 <<<"$bh" | grep -q ' 400' || fail "invalid Host not answered with 400: $(head -1 <<<"$bh")"
check_sec "400" "$bh" 31536000

echo "web-image: HSTS_MAX_AGE passes through"
hs=$web-hsts
new_web "$hs" -e HSTS_MAX_AGE=0
wait_web "$hs"
[ "$(docker exec "$hs" printenv HSTS_MAX_AGE)" = 0 ] || fail "HSTS_MAX_AGE=0 not passed"
docker exec "$hs" nginx -t >/dev/null 2>&1 || fail "nginx -t with HSTS_MAX_AGE=0"

# A bad HSTS_MAX_AGE must stop the container at start, with a message.
for v in abc "" "-1" "1 2"; do
  bad=$web-bad-$RANDOM
  new_web "$bad" -e "HSTS_MAX_AGE=$v"
  docker start "$bad" >/dev/null
  end=$((SECONDS + 20))
  while [ "$(docker inspect -f '{{.State.Running}}' "$bad")" = true ]; do
    [ "$SECONDS" -lt "$end" ] || fail "HSTS_MAX_AGE='$v' did not stop the container"; sleep 1
  done
  [ "$(docker inspect -f '{{.State.ExitCode}}' "$bad")" != 0 ] || fail "HSTS_MAX_AGE='$v' exited 0"
  grep -q "HSTS_MAX_AGE must be a whole number" <<<"$(docker logs "$bad" 2>&1)" || fail "HSTS_MAX_AGE='$v': no message in the log"
done
target=$hs
h0="$(rawheaders /)"
[ "$(rhdr strict-transport-security "$h0")" = "max-age=0" ] || fail "HSTS_MAX_AGE=0 gives: $(rhdr strict-transport-security "$h0")"
check_sec "hsts0" "$h0" 0
target=$web

echo "web-image: mounted certificate"
# mkgen NAME [FILE_TO_DELETE]: a stopped container whose /certs holds a fresh certificate and key.
mkgen() {
  made+=("$1")
  docker run --name "$1" --entrypoint sh "$img" -c '
mkdir /certs && openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 2 \
  -subj "/CN=mounted-cert-test" -addext "subjectAltName=DNS:localhost" \
  -keyout /certs/tls.key -out /certs/tls.crt 2>/dev/null && chmod 644 /certs/tls.key
[ -z "$1" ] || rm "/certs/$1"' sh "${2:-}" >/dev/null
}
# Copy /certs from a generator into a new, not yet started web container as /etc/nginx/certs.
with_certs() { # WEB_NAME GEN_NAME
  new_web "$1"
  docker cp "$2:/certs" - | docker cp - "$1:/etc/nginx/" >/dev/null || fail "cannot copy certs into $1"
}
served_subject() { docker exec "$1" sh -c 'echo | openssl s_client -connect localhost:443 -servername localhost 2>/dev/null | openssl x509 -noout -subject'; }
mkgen "$web-gen"
with_certs "$web-both" "$web-gen"
wait_web "$web-both"
grep -q "using the mounted certificate" <<<"$(docker logs "$web-both" 2>&1)" || fail "mounted certificate not announced"
grep -q 'mounted-cert-test' <<<"$(served_subject "$web-both")" || fail "served certificate is not the mounted one"
[ "$(docker exec "$web-both" stat -c %a /run/tls/tls.key)" = 600 ] || fail "key copied from a 644 mount is not mode 600"
[ -z "$(docker exec "$web-both" find /run/tls -type f -perm /077)" ] || fail "a copied file under /run/tls is group/world accessible"
if grep -q WARNING <<<"$(docker logs "$web-both" 2>&1)"; then fail "warning logged with both files mounted"; fi

# Only one of the two files: fall back to the self-signed certificate.
for missing in tls.key tls.crt; do
  mkgen "$web-gen-$missing" "$missing"
  with_certs "$web-half-$missing" "$web-gen-$missing"
  wait_web "$web-half-$missing"
  grep -q "generated a self-signed certificate" <<<"$(docker logs "$web-half-$missing" 2>&1)" || fail "no self-signed fallback without $missing"
  grep -q 'WARNING: only one of tls.crt and tls.key' <<<"$(docker logs "$web-half-$missing" 2>&1)" || fail "no warning with only one file mounted (missing $missing)"
  if grep -q 'mounted-cert-test' <<<"$(served_subject "$web-half-$missing")"; then fail "used a half-mounted certificate (missing $missing)"; fi
done
echo "web-image: OK"
