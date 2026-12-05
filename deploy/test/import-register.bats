#!/usr/bin/env bats
# B2.7: import.sh registration step against a real Postgres. Needs DB_URL (jdbc, any database on the server),
# DB_USER, DB_PASSWORD and PGURI (postgresql://user:pw@host:port/db, same server, for psql).
# Each test gets its own freshly created database. Run via deploy/test/smoke/import-bats.sh.

bats_load_library bats-support
bats_load_library bats-assert
bats_load_library bats-file

IMPORT="${IMPORT:-import.sh}"
NCBI=GCF_000000001.1_spike
ACC=GCF_000000001.1
DEAD_URL="jdbc:postgresql://127.0.0.1:1/nothing"

setup() {
  : "${DB_URL:?}" "${DB_USER:?}" "${DB_PASSWORD:?}" "${PGURI:?}"
  DATA="$BATS_TEST_TMPDIR/data"
  mkdir "$DATA"
  SET="$DATA/$ACC/ncbi-refseq-test1"
  DB="reg_${BATS_TEST_NUMBER}_$$_$RANDOM"
  psql -qAt "$PGURI" -c "create database $DB" >/dev/null
  REAL_URL="${DB_URL%/*}/$DB"
  TESTDB_URI="${PGURI%/*}/$DB"
}

teardown() {
  [ -z "${DB:-}" ] || psql -qAt "$PGURI" -c "drop database if exists $DB with (force)" >/dev/null || true
}

# import.sh against the fixture mirror and this test's database; DB_URL may be overridden per call.
imp() { DB_URL="${URL:-$REAL_URL}" run bash "$IMPORT" --mirror file:///fixtures --data-dir "$DATA" "$@"; }
q() { psql -qAt "$TESTDB_URI" -c "$1"; }
# "none" when the CLI never reached the database (no migration ran).
counts() { [ "$(q "select to_regclass('annotation_set') is null")" = f ] || { echo none; return; }
  q "select (select count(*) from assembly) || ' ' || (select count(*) from sequence) || ' ' || (select count(*) from annotation_set) || ' ' || (select count(*) from annotation_set where is_default)"; }

@test "a fresh import registers 1 assembly, 3 sequences and a default annotation set" {
  imp --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "registered $ACC ncbi-refseq-test1 (new assembly, 3 sequences, default)"
  assert_output --partial "done: $ACC ncbi-refseq-test1"
  assert_equal "$(counts)" "1 3 1 1"
  assert_equal "$(q "select slug || '|' || is_default from annotation_set")" "ncbi-refseq-test1|true"
}

@test "re-running the same import reports already registered and changes nothing" {
  imp --annotation-release TEST1 $NCBI
  assert_success
  imp --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "already present"
  assert_output --partial "already registered"
  assert_equal "$(counts)" "1 3 1 1"
}

@test "a second release is registered as not default on the same assembly" {
  imp --annotation-release TEST1 $NCBI
  assert_success
  imp --annotation-release TEST2 $NCBI
  assert_success
  assert_output --partial "registered $ACC ncbi-refseq-test2 (existing assembly, not default)"
  assert_equal "$(counts)" "1 3 2 1"
  assert_equal "$(q "select is_default::text from annotation_set where slug = 'ncbi-refseq-test2'")" "false"
  assert_equal "$(q "select is_default::text from annotation_set where slug = 'ncbi-refseq-test1'")" "true"
}

@test "unreachable database: exit 3, files kept, and a re-run with the real URL registers" {
  URL="$DEAD_URL" imp --annotation-release TEST1 $NCBI
  assert_failure 3
  assert_output --partial "registration failed (exit 1)"
  assert_output --partial "files are kept in $SET"
  assert_file_exists "$SET/manifest.tsv"
  assert_file_exists "$DATA/$ACC/sequence/assembly.tsv"
  assert_equal "$(counts)" none
  imp --annotation-release TEST1 $NCBI
  assert_success
  assert_output --partial "already present"
  assert_output --partial "registered $ACC ncbi-refseq-test1 (new assembly, 3 sequences, default)"
  assert_equal "$(counts)" "1 3 1 1"
}

@test "an existing set with a different source/release is refused before any DB access" {
  imp --annotation-release TEST1 $NCBI
  assert_success
  # A dead DB_URL would give exit 3 if the CLI were reached; the refusal must come first, with exit 1.
  URL="$DEAD_URL" imp --annotation-source "ncbi refseq" --annotation-release test1 $NCBI
  assert_failure 1
  assert_output --partial "holds source 'NCBI RefSeq' release 'TEST1'"
  refute_output --partial "registration failed"
  assert_equal "$(counts)" "1 3 1 1"
}

@test "missing DB_PASSWORD: exit 3 with the CLI's message passed through, files kept" {
  run env -u DB_PASSWORD DB_URL="$REAL_URL" bash "$IMPORT" --mirror file:///fixtures --data-dir "$DATA" --annotation-release TEST1 $NCBI
  assert_failure 3
  assert_output --partial "Missing DB_PASSWORD"
  assert_output --partial "files are kept in $SET"
  assert_file_exists "$SET/manifest.tsv"
  assert_equal "$(counts)" none
}
