#!/usr/bin/env bash
# Downloads one NCBI RefSeq assembly from a mirror and writes the files under <data-dir>/<accession>/.
# Usage: import.sh [--mirror URL] [--data-dir DIR] [--annotation-source TEXT] [--no-register] --annotation-release TEXT <ncbi-dir>
#   <ncbi-dir>  NCBI FTP directory name, e.g. GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal
set -Eeuo pipefail
umask 022
export LC_ALL=C

mirror="https://ftp.ncbi.nlm.nih.gov"
data_dir="/data"
ann_source="NCBI RefSeq"
ann_release=""
register=1
ncbi_dir=""
work=""
made_asm_dir=""

synopsis="usage: import.sh [--mirror URL] [--data-dir DIR] [--annotation-source TEXT] [--no-register] --annotation-release TEXT <ncbi-dir>"
usage() { echo "$synopsis" >&2; exit 2; }
help() {
  echo "$synopsis"
  echo "  <ncbi-dir>  NCBI FTP directory name, e.g. GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal"
  echo "Needs free space in <data-dir> of roughly 10 times the size of the downloaded files."
  echo "After the file steps it runs: genome-browser register-assembly <set-dir> (skipped with --no-register)."
  echo "Exit codes: 0 ok, 1 a step failed or was refused, 2 usage error, 3 files kept but registration failed (fix the cause, re-run the same command)."
  exit 0
}
die() { echo "import: error: $*" >&2; exit 1; }
log() { echo "import: $*"; }

while [ $# -gt 0 ]; do
  case "$1" in
    --mirror) [ $# -ge 2 ] || usage; mirror="${2%/}"; shift 2 ;;
    --data-dir) [ $# -ge 2 ] || usage; data_dir="${2%/}"; shift 2 ;;
    --annotation-source) [ $# -ge 2 ] || usage; ann_source="$2"; shift 2 ;;
    --annotation-release) [ $# -ge 2 ] || usage; ann_release="$2"; shift 2 ;;
    --no-register) register=0; shift ;;
    -h|--help) help ;;
    -*) echo "import: unknown option $1" >&2; usage ;;
    *) [ -z "$ncbi_dir" ] || usage; ncbi_dir="$1"; shift ;;
  esac
done
[ -n "$ncbi_dir" ] && [ -n "$ann_release" ] || usage

[[ "$ncbi_dir" =~ ^(GCF_([0-9]{3})([0-9]{3})([0-9]{3})\.[0-9]+)_([A-Za-z0-9._-]+)$ ]] \
  || { echo "import: <ncbi-dir> must look like GCF_000000001.1_name" >&2; exit 2; }
accession="${BASH_REMATCH[1]}"
remote="$mirror/genomes/all/GCF/${BASH_REMATCH[2]}/${BASH_REMATCH[3]}/${BASH_REMATCH[4]}/$ncbi_dir"
for v in "$ann_source" "$ann_release"; do
  [[ "$v" =~ ^[[:print:]]{1,100}$ && "$v" != *$'\t'* ]] || { echo "import: annotation source/release must be 1-100 printable characters" >&2; exit 2; }
done
slug="$(printf '%s-%s' "$ann_source" "$ann_release" | tr 'A-Z' 'a-z' | sed -E 's/[^a-z0-9._]+/-/g; s/^-+//; s/-+$//')"
[[ "$slug" =~ ^[a-z0-9][a-z0-9._-]{0,63}$ && "$slug" != sequence ]] || { echo "import: cannot derive a valid annotation set id from '$ann_source' '$ann_release' (got '$slug')" >&2; exit 2; }
track_id="annotations-$slug"

asm_dir="$data_dir/$accession"
seq_dir="$asm_dir/sequence"
set_dir="$asm_dir/$slug"

# Any failure not already reported by die ends here with exit code 1, never a tool's own code.
cleanup() {
  [ -z "$work" ] || rm -rf "$work"
  [ -z "$made_asm_dir" ] || rmdir "$asm_dir" 2>/dev/null || :
}
trap 'echo "import: error: step failed: $BASH_COMMAND (line $LINENO)" >&2; exit 1' ERR
trap 'exit 130' INT
trap 'exit 143' TERM
trap cleanup EXIT

[ -d "$data_dir" ] && [ -w "$data_dir" ] || die "$data_dir is not a writable directory"
[ "$register" = 0 ] || command -v genome-browser >/dev/null || die "genome-browser is not on PATH; cannot register (use --no-register to skip)"

# One import at a time per data dir.
exec 9>"$data_dir/.import.lock"
flock -n 9 || die "another import is running (lock $data_dir/.import.lock)"

# Under the lock no other import runs, so anything left in .import-tmp is from a killed run.
rm -rf "$data_dir/.import-tmp"
mkdir -p "$data_dir/.import-tmp"
work="$(mktemp -d "$data_dir/.import-tmp/$accession-$slug.XXXXXX")"

fetch() { curl -fsSL --retry 3 --retry-delay 2 -o "$work/dl/$1" "$remote/$1" || die "download failed: $remote/$1"; }
# md5 listed for a file in md5checksums.txt, which names files as ./name or name
md5_listed() { awk -v f="$1" '$2 == "./" f || $2 == f { print $1; exit }' "$work/dl/md5checksums.txt"; }
mkdir "$work/dl"

if [ -f "$set_dir/manifest.tsv" ]; then
  m() { awk -F'\t' -v k="$1" '$1 == k { print $2 }' "$set_dir/manifest.tsv"; }
  [ "$(m annotation_source)" = "$ann_source" ] && [ "$(m annotation_release)" = "$ann_release" ] \
    || die "$set_dir holds source '$(m annotation_source)' release '$(m annotation_release)', not '$ann_source' '$ann_release'"
  log "annotation set already present: $set_dir (files untouched)"
else
  [ ! -e "$set_dir" ] || die "$set_dir exists but has no manifest.tsv; it is not ours or is incomplete; remove it by hand"
  log "download $remote"
  fetch md5checksums.txt
  fetch "${ncbi_dir}_assembly_report.txt"
  fetch "${ncbi_dir}_genomic.gff.gz"
  need_seq=0
  if [ -f "$seq_dir/assembly.tsv" ]; then
    log "sequence already present: $seq_dir"
  else
    [ ! -e "$seq_dir" ] || die "$seq_dir exists but has no assembly.tsv; remove it by hand"
    need_seq=1
    fetch "${ncbi_dir}_genomic.fna.gz"
  fi

  log "verify md5"
  for p in "$work"/dl/*; do
    f="${p##*/}"
    [ "$f" = md5checksums.txt ] && continue
    want="$(md5_listed "$f")"
    [ -n "$want" ] || die "no md5 for $f in md5checksums.txt"
    got="$(md5sum "$p" | cut -d' ' -f1)"
    [ "$want" = "$got" ] || die "md5 mismatch for $f: want $want got $got"
  done

  report="$work/dl/${ncbi_dir}_assembly_report.txt"
  hdr() { sed -n "/^# $1:/{s/^# $1:[[:space:]]*//;s/\r\$//;p;q}" "$report"; }
  [ "$(hdr 'RefSeq assembly accession')" = "$accession" ] || die "assembly report is for '$(hdr 'RefSeq assembly accession')', not $accession"

  if [ "$need_seq" = 1 ]; then
    asm_name="$(hdr 'Assembly name')"
    organism="$(hdr 'Organism name' | sed -E 's/ \([^()]*\)$//')"
    taxid="$(hdr 'Taxid')"
    [ -n "$asm_name" ] && [ ${#asm_name} -le 200 ] || die "assembly report has no usable 'Assembly name' (1-200 characters)"
    [ -n "$organism" ] && [ ${#organism} -le 200 ] || die "assembly report has no usable 'Organism name' (1-200 characters)"
    [[ "$taxid" =~ ^[1-9][0-9]{0,9}$ ]] && [ "$taxid" -le 2147483647 ] || die "assembly report 'Taxid' is not a positive integer: '$taxid'"

    sw="$work/sequence"; mkdir "$sw"
    log "fasta: bgzip + faidx"
    gzip -dc "$work/dl/${ncbi_dir}_genomic.fna.gz" | bgzip -c > "$sw/genomic.fna.gz"
    samtools faidx "$sw/genomic.fna.gz"   # writes .fai and .gzi
    log "aliases from assembly report"
    # report columns: 1 Sequence-Name, 5 GenBank-Accn, 7 RefSeq-Accn, 9 Sequence-Length, 10 UCSC-style-name
    # Same rules as AssemblyRegistration.from: names and aliases are distinct across the assembly.
    awk -F'\t' '
      function bad_msg(s) { print s > "/dev/stderr"; bad = 1 }
      FNR == NR { if ($0 !~ /^#/) { sub(/\r$/, ""); if ($7 != "na") { row[$7] = $0 } } next }
      { names[++n] = $1; lens[n] = $2; isname[$1] = 1 }
      END {
        for (i = 1; i <= n; i++) {
          name = names[i]
          if (name !~ /^[!-~]+$/ || length(name) > 255) { bad_msg("sequence name not usable: " name); continue }
          if (!(name in row)) { bad_msg("no assembly report row for " name); continue }
          split(row[name], r, "\t")
          if (r[9] != lens[i]) { bad_msg("length mismatch for " name ": fasta " lens[i] ", report " r[9]); continue }
          line = name; delete seen; seen[name] = 1
          k = split(r[1] "\t" r[5] "\t" r[10], a, "\t")
          for (j = 1; j <= k; j++) {
            al = a[j]
            if (al == "na" || al == "" || (al in seen)) continue
            seen[al] = 1
            if (al !~ /^[!-~]+$/ || length(al) > 255) bad_msg("alias of " name " not usable: " al)
            else if (al in isname) bad_msg("alias " al " of " name " is also a sequence name")
            else if ((al in owner) && owner[al] != name) bad_msg("alias " al " is used by both " owner[al] " and " name)
            else { owner[al] = name; line = line "\t" al }
          }
          out[i] = line
        }
        if (n == 0) bad_msg("the FASTA has no sequences")
        if (bad) exit 1
        for (i = 1; i <= n; i++) print out[i]
      }' "$report" "$sw/genomic.fna.gz.fai" > "$sw/aliases.txt" || die "assembly report does not match the FASTA"
    { printf 'format\t1\n'
      printf 'accession\t%s\n' "$accession"
      printf 'assembly_name\t%s\n' "$asm_name"
      printf 'organism\t%s\n' "$organism"
      printf 'taxon_id\t%s\n' "$taxid"
      printf 'source\t%s\n' "NCBI RefSeq"
      printf 'fasta_md5\t%s\n' "$(md5sum "$work/dl/${ncbi_dir}_genomic.fna.gz" | cut -d' ' -f1)"
    } > "$sw/assembly.tsv"
    cp "$report" "$sw/assembly_report.txt"
  else
    want="$(md5_listed "${ncbi_dir}_genomic.fna.gz")"
    have="$(awk -F'\t' '$1 == "fasta_md5" { print $2 }' "$seq_dir/assembly.tsv")"
    [ -n "$want" ] && [ -n "$have" ] || die "no FASTA md5 to compare: NCBI '$want', recorded in $seq_dir '$have'"
    [ "$want" = "$have" ] || die "NCBI FASTA md5 ($want) differs from the one in $seq_dir ($have)"
  fi

  log "gff: drop region and alignment features, sort, bgzip, tabix"
  aw="$work/annotations"; mkdir "$aw"
  # Alignment types: keep in step with AlignmentTypes.scala (backend/domain).
  skip_types="region cDNA_match EST_match match match_part nucleotide_match protein_match translated_nucleotide_match nucleotide_to_protein_match expressed_sequence_match"
  # One streaming pass: comment lines go to gff.head, features to sort. Features in the order tabix needs follow the headers.
  gzip -dc "$work/dl/${ncbi_dir}_genomic.gff.gz" \
    | awk -F'\t' -v head="$work/gff.head" -v skip="$skip_types" '
        BEGIN { n = split(skip, t, " "); for (i = 1; i <= n; i++) drop[t[i]] = 1 }
        { sub(/\r$/, "") }
        /^##FASTA/ { print "GFF with embedded ##FASTA is not supported" > "/dev/stderr"; rc = 1; exit }
        /^#/ { if ($0 != "###") print > head; next }
        $0 == "" { next }
        NF != 9 { print "GFF line " NR " has " NF " columns, expected 9: " substr($0, 1, 100) > "/dev/stderr"; rc = 1; exit }
        !($3 in drop) { feat++; print }
        END {
          if (rc) exit rc
          close(head)
          if (!feat) { print "GFF has no feature lines (other than region and alignment rows)" > "/dev/stderr"; exit 1 }
        }' \
    | sort -T "$work" -t "$(printf '\t')" -k1,1 -k4,4n -k5,5n > "$work/gff.body" \
    || die "could not process the GFF (see above)"
  { cat "$work/gff.head" 2>/dev/null || :; cat "$work/gff.body"; } | bgzip -c > "$aw/genes.gff.gz"
  rm -f "$work/gff.head" "$work/gff.body"
  tabix -p gff "$aw/genes.gff.gz"
  log "text index"
  ( cd "$work" && NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=4096}" \
      jbrowse text-index --file "$aw/genes.gff.gz" --fileId "$track_id" --out "$aw" --quiet ) > "$work/ti.log" 2>&1 \
    || { cat "$work/ti.log" >&2; die "jbrowse text-index failed"; }
  rm -f "$aw/trix/"*_meta.json  # holds an absolute build path
  [ -s "$aw/trix/genes.gff.gz.ix" ] && [ -s "$aw/trix/genes.gff.gz.ixx" ] || { ls -R "$aw" >&2; die "text index files missing"; }
  { printf 'format\t1\n'
    printf 'accession\t%s\n' "$accession"
    printf 'annotation_set\t%s\n' "$slug"
    printf 'annotation_source\t%s\n' "$ann_source"
    printf 'annotation_release\t%s\n' "$ann_release"
    printf 'gff_md5\t%s\n' "$(md5sum "$work/dl/${ncbi_dir}_genomic.gff.gz" | cut -d' ' -f1)"
  } > "$aw/manifest.tsv"

  chmod -R a+rX "$aw"
  [ "$need_seq" = 0 ] || chmod -R a+rX "$work/sequence"
  if [ ! -d "$asm_dir" ]; then mkdir "$asm_dir"; made_asm_dir=1; fi
  if [ "$need_seq" = 1 ]; then mv -T "$work/sequence" "$seq_dir" || die "could not move sequence files into $seq_dir"; log "wrote $seq_dir"; fi
  mv -T "$aw" "$set_dir" || die "could not move annotation files into $set_dir"
  log "wrote $set_dir"
fi

if [ "$register" = 1 ]; then
  log "register $set_dir"
  rc=0
  genome-browser register-assembly "$set_dir" || rc=$?
  if [ "$rc" != 0 ]; then
    echo "import: error: registration failed (exit $rc); files are kept in $set_dir; fix the cause and re-run the same command" >&2
    exit 3
  fi
fi

log "done: $accession $slug"
