#!/usr/bin/env bats
# B2.6: import.sh against the fixture mirror (test/fixtures/tiny mounted at /fixtures, read-only). Run in the test image via deploy/test/smoke/import-bats.sh.

bats_load_library bats-support
bats_load_library bats-assert
bats_load_library bats-file

IMPORT="${IMPORT:-import.sh}"
NCBI=GCF_000000001.1_spike
ACC=GCF_000000001.1
REL=genomes/all/GCF/000/000/001/$NCBI

setup() {
  DATA="$BATS_TEST_TMPDIR/data"
  mkdir "$DATA"
  SET="$DATA/$ACC/ncbi-refseq-test1"
  SEQ="$DATA/$ACC/sequence"
}

run_import() { run bash "$IMPORT" --mirror "${MIRROR_URL:-file:///fixtures}" --data-dir "$DATA" --no-register "$@"; }

# Writable copy of the fixture mirror, for corruption tests.
copy_mirror() {
  MIRROR="$BATS_TEST_TMPDIR/mirror"
  mkdir "$MIRROR"
  cp -r /fixtures/genomes "$MIRROR/"
  chmod -R u+w "$MIRROR"
  MIRROR_URL="file://$MIRROR"
}

# --- helpers for the mutation tests (operate on the writable mirror copy) ---
mdir() { echo "$MIRROR/$REL"; }
# Recompute md5checksums.txt after editing files in the mirror copy.
remd5() { ( cd "$(mdir)" && for f in ${NCBI}_*; do printf '%s  ./%s
' "$(md5sum "$f" | cut -d' ' -f1)" "$f"; done > md5checksums.txt ); }
# Rewrite the mirror's GFF through a shell filter on the decompressed text.
edit_gff() { local f; f="$(mdir)/${NCBI}_genomic.gff.gz"; gzip -dc "$f" | "$@" | gzip -c > "$f.new"; mv "$f.new" "$f"; remd5; }
edit_report() { sed -i "$1" "$(mdir)/${NCBI}_assembly_report.txt"; remd5; }
assert_no_acc_dir() { assert_dir_not_exists "$DATA/$ACC"; run ls -A "$DATA/.import-tmp"; assert_output ""; }

@test "imports the fixture into sequence/ and the annotation set directory" {
  run_import --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "done: $ACC ncbi-refseq-test1"
  for f in genomic.fna.gz genomic.fna.gz.fai genomic.fna.gz.gzi aliases.txt assembly.tsv assembly_report.txt; do assert_file_not_empty "$SEQ/$f"; done
  for f in genes.gff.gz genes.gff.gz.tbi trix/genes.gff.gz.ix trix/genes.gff.gz.ixx manifest.tsv; do assert_file_not_empty "$SET/$f"; done
  run ls -A "$DATA/.import-tmp"; assert_output ""
}

@test "fasta is bgzipped and faidx gives names and lengths from the FASTA" {
  run_import --annotation-release TEST1 $NCBI
  run cut -f1,2 "$SEQ/genomic.fna.gz.fai"
  assert_output "$(printf 'NC_000001.1\t5000\nNC_000002.1\t3000\nNW_000003.1\t800')"
  run samtools faidx "$SEQ/genomic.fna.gz" NC_000001.1:5000-5000
  assert_success
  assert_line --index 1 --regexp '^[ACGT]$'
  run samtools faidx "$SEQ/genomic.fna.gz" NW_000003.1:800-800
  assert_success
  assert_line --index 1 --regexp '^[ACGT]$'
}

@test "aliases come from the assembly report, keyed by RefSeq accession" {
  run_import --annotation-release TEST1 $NCBI
  run cat "$SEQ/aliases.txt"
  assert_output "$(printf 'NC_000001.1\t1\tCM900001.1\tchr1\nNC_000002.1\t2\tCM900002.1\tchr2\nNW_000003.1\tscaffold3\tJAAAAA900003.1')"
}

@test "gff has no region features, is sorted, and tabix answers range queries" {
  run_import --annotation-release TEST1 $NCBI
  run bash -c "zcat '$SET/genes.gff.gz' | awk -F'\t' '\$3 == \"region\"' | wc -l"
  assert_output 0
  run bash -c "tabix '$SET/genes.gff.gz' NC_000001.1:2300-2300 | cut -f3,4,5 | sort"
  assert_output "$(printf 'exon\t2101\t2300\ngene\t1101\t2300\nmRNA\t1101\t2300')"
  run tabix "$SET/genes.gff.gz" NC_000002.1:3000-3000
  assert_line --partial "orxD"
}

@test "usage errors: missing release, GCA accession, junk name all exit 2" {
  run bash "$IMPORT" --data-dir "$DATA" --no-register $NCBI
  assert_failure 2
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-release TEST1 GCA_000000001.1_spike
  assert_failure 2
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-release TEST1 "junk name"
  assert_failure 2
  assert_dir_not_exists "$DATA/$ACC"
}

@test "text index finds genes by name and points at the track id" {
  run_import --annotation-release TEST1 $NCBI
  run grep '^orxb ' "$SET/trix/genes.gff.gz.ix"
  assert_success
  assert_output --partial '"annotations-ncbi-refseq-test1"'
  assert_file_not_exists "$SET/trix/genes.gff.gz_meta.json"
}

@test "manifests record the catalog facts" {
  run_import --annotation-release TEST1 $NCBI
  run cat "$SEQ/assembly.tsv"
  assert_line "$(printf 'accession\tGCF_000000001.1')"
  assert_line "$(printf 'assembly_name\tspike')"
  assert_line "$(printf 'organism\tSpikeus testensis')"
  assert_line "$(printf 'taxon_id\t900000')"
  run cat "$SET/manifest.tsv"
  assert_line "$(printf 'annotation_set\tncbi-refseq-test1')"
  assert_line "$(printf 'annotation_source\tNCBI RefSeq')"
  assert_line "$(printf 'annotation_release\tTEST1')"
}

@test "md5 mismatch fails and leaves nothing behind" {
  copy_mirror
  printf 'x' >> "$MIRROR/$REL/${NCBI}_genomic.gff.gz"
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "md5 mismatch"
  assert_dir_not_exists "$DATA/$ACC"
  run ls -A "$DATA/.import-tmp"; assert_output ""
}

@test "missing file on the mirror fails" {
  copy_mirror
  rm "$MIRROR/$REL/${NCBI}_assembly_report.txt"
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "download failed"
  assert_dir_not_exists "$DATA/$ACC"
}

@test "re-running the same import leaves files untouched" {
  run_import --annotation-release TEST1 $NCBI
  before="$(stat -c %Y "$SET/genes.gff.gz")"
  sleep 1
  run_import --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "already present"
  assert_equal "$(stat -c %Y "$SET/genes.gff.gz")" "$before"
}

@test "a second release gets its own directory and reuses sequence/" {
  run_import --annotation-release TEST1 $NCBI
  fai="$(stat -c %Y "$SEQ/genomic.fna.gz.fai")"
  run_import --annotation-release TEST2 $NCBI
  assert_success
  assert_file_not_empty "$DATA/$ACC/ncbi-refseq-test2/genes.gff.gz"
  assert_equal "$(stat -c %Y "$SEQ/genomic.fna.gz.fai")" "$fai"
}

@test "refuses a set directory it did not finish" {
  mkdir -p "$SET"
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "no manifest.tsv"
}

@test "refuses when the existing set was imported with a different source or release" {
  run_import --annotation-release TEST1 $NCBI
  run_import --annotation-source "ncbi refseq" --annotation-release test1 $NCBI
  assert_failure 1
  assert_output --partial "holds source 'NCBI RefSeq' release 'TEST1'"
}

@test "clears temp dirs left by a killed run" {
  mkdir -p "$DATA/.import-tmp/stale.abc"
  run_import --annotation-release TEST1 $NCBI
  assert_success
  assert_dir_not_exists "$DATA/.import-tmp/stale.abc"
}

@test "gff output is sorted by sequence and start" {
  run_import --annotation-release TEST1 $NCBI
  assert_success
  run bash -c "zcat '$SET/genes.gff.gz' | grep -v '^#' | sort -c -t\"\$(printf '\t')\" -k1,1 -k4,4n"
  assert_success
}

@test "--help exits 0 and prints usage" {
  run bash "$IMPORT" --help
  assert_success
  assert_output --partial "usage"
}

@test "usage errors print a message" {
  run bash "$IMPORT" --data-dir "$DATA" --no-register $NCBI
  assert_failure 2
  assert_output --partial "usage"
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-release TEST1 GCA_000000001.1_spike
  assert_failure 2
  assert_output --partial "must look like"
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-release TEST1 "junk name"
  assert_failure 2
  assert_output --partial "must look like"
}

@test "a source/release that slugs to 'sequence' is a usage error" {
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-source sequence --annotation-release - $NCBI
  assert_failure 2
  assert_output --partial "cannot derive"
  assert_dir_not_exists "$DATA/$ACC"
}

@test "a source/release that slugs to nothing is a usage error" {
  run bash "$IMPORT" --data-dir "$DATA" --no-register --annotation-source '!!' --annotation-release '!!' $NCBI
  assert_failure 2
  assert_output --partial "cannot derive"
}

@test "missing md5 entry for a downloaded file fails" {
  copy_mirror
  grep -v genomic.gff.gz "$(mdir)/md5checksums.txt" > "$BATS_TEST_TMPDIR/md5" && cp "$BATS_TEST_TMPDIR/md5" "$(mdir)/md5checksums.txt"
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "no md5 for"
  assert_no_acc_dir
}

@test "sequence reuse with a different FASTA md5 is refused and changes nothing" {
  run_import --annotation-release TEST1 $NCBI
  assert_success
  before="$(cd "$DATA" && find . -type f -not -path './.import*' -exec stat -c '%n %Y %s' {} + | sort)"
  copy_mirror
  f="$(mdir)/${NCBI}_genomic.fna.gz"
  gzip -dc "$f" | sed '1s/$/ changed/' | gzip -c > "$f.new"; mv "$f.new" "$f"; remd5
  run_import --annotation-release TEST2 $NCBI
  assert_failure 1
  assert_output --partial "differs"
  assert_dir_not_exists "$DATA/$ACC/ncbi-refseq-test2"
  assert_equal "$(cd "$DATA" && find . -type f -not -path './.import*' -exec stat -c '%n %Y %s' {} + | sort)" "$before"
}

@test "a FASTA sequence missing from the assembly report fails" {
  copy_mirror
  edit_report '/NW_000003.1/d'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "no assembly report row for NW_000003.1"
  assert_no_acc_dir
}

@test "a length mismatch between the report and the FASTA fails" {
  copy_mirror
  edit_report 's/\t800\t/\t801\t/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "length mismatch for NW_000003.1"
  assert_no_acc_dir
}

@test "a GFF with an embedded ##FASTA is refused" {
  copy_mirror
  edit_gff bash -c 'cat; printf "##FASTA\n>x\nACGT\n"'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "##FASTA"
  assert_no_acc_dir
}

@test "a GFF with only comments fails with a message" {
  copy_mirror
  edit_gff grep '^#'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "import: error:"
  assert_no_acc_dir
}

@test "alignment rows of every type (parentless, multi-row) are dropped and the genes survive" {
  copy_mirror
  # The types come from import.sh itself (the line AlignmentTypesDriftSuite also checks against the Scala list).
  local types script="$IMPORT"
  [ -f "$script" ] || script="$(command -v "$IMPORT")"
  types="$(sed -n 's/^ *skip_types="\(.*\)"$/\1/p' "$script")"
  [ -n "$types" ]
  edit_gff bash -c 'cat; i=0
    for t in $1; do
      i=$((i + 1))
      printf "NC_000001.1\tRefSeq\t%s\t%d\t%d\t.\t+\t.\tID=aln-%d;Target=XM_1 1 100 +\n" "$t" $((10 * i)) $((10 * i + 99)) "$i"
      printf "NC_000001.1\tRefSeq\t%s\t%d\t%d\t.\t+\t.\tID=aln-%d;Target=XM_1 101 200 +\n" "$t" $((10 * i + 200)) $((10 * i + 299)) "$i"
    done' _ "$types"
  run_import --annotation-release TEST1 $NCBI
  assert_success
  run bash -c "zcat '$SET/genes.gff.gz' | grep -v '^#' | cut -f3 | sort -u | tr '\n' ' '"
  assert_output "exon gene mRNA "
  run bash -c "zcat '$SET/genes.gff.gz' | grep -c 'aln-'"
  assert_output 0
  run tabix "$SET/genes.gff.gz" NC_000002.1:3000-3000
  assert_line --partial "orxD"
}

@test "a GFF with only region and alignment rows fails with the no-feature-lines error" {
  copy_mirror
  edit_gff awk -F'\t' '/^#/ || $3 == "region" || $3 == "cDNA_match"'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "no feature lines"
  assert_no_acc_dir
}

@test "a data line without 9 columns fails and names the line" {
  copy_mirror
  edit_gff bash -c 'cat; printf "BADLINE\tonly\tthree\n"'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "BADLINE"
  assert_no_acc_dir
}

@test "a concurrent import on the same data dir is refused" {
  flock "$DATA/.import.lock" sleep 60 &
  holder=$!
  sleep 1
  run_import --annotation-release TEST1 $NCBI
  kill "$holder" 2>/dev/null || true
  assert_failure 1
  assert_output --partial "another import is running"
  assert_dir_not_exists "$DATA/$ACC"
}

@test "a data dir that is not writable fails" {
  [ "$(id -u)" != 0 ] || skip "running as root"
  chmod 555 "$DATA"
  run_import --annotation-release TEST1 $NCBI
  chmod 755 "$DATA"
  assert_failure 1
  assert_output --partial "not a writable directory"
}

@test "organism drops only a trailing common name, parentheses elsewhere stay" {
  copy_mirror
  edit_report 's/^# Organism name:.*/# Organism name:  Spikeus (var. x) testensis (synthetic)/'
  run_import --annotation-release TEST1 $NCBI
  assert_success
  run cat "$SEQ/assembly.tsv"
  assert_line "$(printf 'organism\tSpikeus (var. x) testensis')"
}

# --- assembly report validation: each failure leaves nothing behind ---
@test "an empty organism name in the report fails" {
  copy_mirror
  edit_report 's/^# Organism name:.*/# Organism name:/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "Organism name"
  assert_no_acc_dir
}

@test "an empty assembly name in the report fails" {
  copy_mirror
  edit_report 's/^# Assembly name:.*/# Assembly name:/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "Assembly name"
  assert_no_acc_dir
}

@test "a non-numeric taxid fails" {
  copy_mirror
  edit_report 's/^# Taxid:.*/# Taxid:          abc/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "Taxid"
  assert_no_acc_dir
}

@test "a zero taxid fails" {
  copy_mirror
  edit_report 's/^# Taxid:.*/# Taxid:          0/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "Taxid"
  assert_no_acc_dir
}

@test "an alias used by two sequences fails" {
  copy_mirror
  edit_report '/NC_000002.1/s/CM900002.1/CM900001.1/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "CM900001.1 is used by both"
  assert_no_acc_dir
}

@test "an alias equal to another sequence's name fails" {
  copy_mirror
  edit_report '/NC_000002.1/s/CM900002.1/NC_000001.1/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "is also a sequence name"
  assert_no_acc_dir
}

@test "an alias containing a space fails" {
  copy_mirror
  edit_report '/NW_000003.1/s/\tna$/\tbad name/'
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "not usable"
  assert_no_acc_dir
}

@test "an alias with non-ASCII characters fails" {
  copy_mirror
  edit_report "/NW_000003.1/s/\tna\$/\tch$(printf '\xc3\xa9')/"
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "not usable"
  assert_no_acc_dir
}

@test "output is world-readable even when the caller's umask is 077" {
  run bash -c "umask 077; exec bash '$IMPORT' --mirror file:///fixtures --data-dir '$DATA' --no-register --annotation-release TEST1 $NCBI"
  assert_success
  run find "$DATA/$ACC" -type f ! -perm -o=r
  assert_output ""
  run find "$DATA/$ACC" -type d ! -perm -o=rx
  assert_output ""
  assert_file_not_empty "$SET/genes.gff.gz"
}

@test "a corrupt FASTA that passes md5 fails with 'step failed' and exit 1" {
  copy_mirror
  printf 'this is not gzip' > "$(mdir)/${NCBI}_genomic.fna.gz"; remd5
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "import: error: step failed:"
  assert_no_acc_dir
}

@test "a corrupt GFF that passes md5 fails with exit 1" {
  copy_mirror
  printf 'this is not gzip' > "$(mdir)/${NCBI}_genomic.gff.gz"; remd5
  run_import --annotation-release TEST1 $NCBI
  assert_failure 1
  assert_output --partial "import: error:"
  assert_no_acc_dir
}

@test "--no-register never calls the CLI: succeeds with DB_* unset and genome-browser off PATH" {
  run env -u DB_URL -u DB_USER -u DB_PASSWORD PATH=/usr/local/bin:/usr/bin:/bin \
    bash "$IMPORT" --mirror file:///fixtures --data-dir "$DATA" --no-register --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "done: $ACC ncbi-refseq-test1"
  refute_output --partial "register $SET"
}
