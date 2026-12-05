#!/usr/bin/env bash
# B1.2: the CLI image and its test target build, and every tool runs, including a real
# `jbrowse text-index` (proves the npm `decompress` override did not break what we use; text-index itself never loads decompress, only create/upgrade do).
source "$(dirname "${BASH_SOURCE[0]}")/_lib.sh"
img=genome-browser-cli:smoke

echo "cli-image: build"
docker build -q -f deploy/cli/Dockerfile --target cli -t "$img" . >/dev/null || fail "cli image build failed"
docker build -q -f deploy/cli/Dockerfile --target test -t "$img-test" . >/dev/null || fail "test image build failed"

# Docker Desktop on Windows wants a Windows path for bind mounts; Linux uses $root as is.
fixtures="$root/test/fixtures/tiny"
if mixed="$(cd "$fixtures" && pwd -W 2>/dev/null)"; then fixtures="$mixed"; fi
[ -d "$root/test/fixtures/tiny/genomes" ] || fail "fixtures missing"

echo "cli-image: tools"
# Fixture mounted read-only; all writes happen inside the container (avoids host uid issues).
docker run --rm -e NVMRC="$(cat .nvmrc)" -v "$fixtures:/fixtures:ro" "$img" bash -euo pipefail -c '
  die() { echo "FAIL: $*" >&2; exit 1; }
  [ "$(id -u)" != 0 ] || die "runs as root"
  [ "$(pwd)" = /data ] || die "workdir is $(pwd)"
  genome-browser --help >/dev/null 2>&1 || die "genome-browser --help"
  java -version 2>&1 | grep -q "\"21\." || die "java is not 21"
  samtools --version | grep -q "^samtools 1\." || die "samtools"
  bgzip --version | grep -q "^bgzip (htslib)" || die "bgzip"
  tabix --version | grep -q "^tabix (htslib)" || die "tabix"
  [ "$(node --version)" = "v$NVMRC" ] || die "node $(node --version), want v$NVMRC"
  jbrowse --version | grep -q "version 4.3.0$" || die "jbrowse version: $(jbrowse --version)"
  for t in curl gzip zcat sort awk md5sum; do command -v "$t" >/dev/null || die "missing $t"; done

  # Tools work on real input, not just --version.
  w=$(mktemp -d)
  printf ">s\nACGTACGTAC\n" | bgzip -c > "$w/t.fa.gz"
  samtools faidx "$w/t.fa.gz"
  grep -q "^s	10	" "$w/t.fa.gz.fai" || die "faidx output: $(cat "$w/t.fa.gz.fai")"

  # jbrowse text-index on the fixture GFF, workdir /data.
  gff=/fixtures/genomes/all/GCF/000/000/001/GCF_000000001.1_spike/GCF_000000001.1_spike_genomic.gff.gz
  [ -f "$gff" ] || die "fixture gff missing"
  j=$(mktemp -d)
  gunzip -c "$gff" > "$j/t.gff"
  cd /data
  jbrowse text-index --file "$j/t.gff" --out "$j/idx" >"$j/log" 2>&1 || { cat "$j/log" >&2; die "jbrowse text-index failed"; }
  for f in t.gff.ix t.gff.ixx; do [ -s "$j/idx/trix/$f" ] || { cat "$j/log" >&2; die "missing idx/trix/$f"; }; done
  grep -q orxA "$j/idx/trix/t.gff.ix" || die "orxA not in text index"
  rm -rf "$w" "$j"
' -- || fail "cli tools"

echo "cli-image: test target"
docker run --rm "$img-test" bash -c 'bats --version && ls -d /usr/lib/bats/bats-support /usr/lib/bats/bats-assert' \
  >/dev/null || fail "bats or helper libraries missing in test image"
echo "cli-image: OK"
