package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.testkit.DatabaseSuite

import java.sql.SQLException

private[comments] final case class Ids(
    user: Long,
    asm1: Long,
    seq1: Long,
    seq1b: Long,
    asm2: Long,
    seq2: Long,
    set1: Long
)

/** Schema tests for V3__comments.sql: CHECKs, keys, the visibility trigger and index plans. */
class CommentsSchemaSuite extends DatabaseSuite {
  private val Check = "23514"
  private val Unique = "23505"
  private val ForeignKey = "23503"

  private val T = "timestamptz '2026-01-01 00:00:00+00'"
  private val T2 = "timestamptz '2026-01-02 00:00:00+00'"
  private val Hash = "'$argon2id$v=19$m=16,t=1,p=1$c2FsdA$aGFzaA'"

  private val Thread1 = "'00000000-0000-0000-0000-000000000001'"
  private val Thread2 = "'00000000-0000-0000-0000-000000000002'"

  private def run(sql: String): ConnectionIO[Int] = Fragment.const(sql).update.run
  private def long(sql: String): ConnectionIO[Long] = Fragment.const(sql).query[Long].unique

  private def violation(xa: Transactor[IO], sql: String): IO[SQLException] =
    run(sql).transact(xa).attempt.map {
      case Left(e: SQLException) => e
      case Left(e)               => fail(s"unexpected $e")
      case Right(_)              => fail(s"expected a violation for: $sql")
    }

  private def rejects(xa: Transactor[IO], state: String)(sql: String): IO[Unit] =
    violation(xa, sql).map(e => assertEquals(e.getSQLState, state, s"for: $sql -> ${e.getMessage}"))

  private def rejectsConstraint(xa: Transactor[IO], state: String, constraint: String)(sql: String): IO[Unit] =
    violation(xa, sql).map { e =>
      assertEquals(e.getSQLState, state, s"for: $sql -> ${e.getMessage}")
      assert(e.getMessage.contains(constraint), s"expected constraint $constraint in: ${e.getMessage}")
    }

  private def accepts(xa: Transactor[IO])(sql: String): IO[Unit] = run(sql).transact(xa).void

  private def lit(s: String): String = "'" + s.replace("'", "''") + "'"
  // A string of n code points built in SQL, so the test is independent of JDBC encoding.
  private def astral(n: Int): String = s"repeat(chr(128513), $n)"

  private def setup: ConnectionIO[Ids] = for {
    _ <- run("INSERT INTO organism (scientific_name, taxon_id) VALUES ('Testus schemaus', 987654)")
    _ <- run(
      "INSERT INTO assembly (organism_id, accession, name, source) SELECT id, 'GCF_900000001.1', 'one', 's' FROM organism WHERE taxon_id = 987654"
    )
    _ <- run(
      "INSERT INTO assembly (organism_id, accession, name, source) SELECT id, 'GCF_900000002.1', 'two', 's' FROM organism WHERE taxon_id = 987654"
    )
    a1 <- long("SELECT id FROM assembly WHERE accession = 'GCF_900000001.1'")
    a2 <- long("SELECT id FROM assembly WHERE accession = 'GCF_900000002.1'")
    _ <- run(
      s"INSERT INTO sequence (assembly_id, ordinal, name, length) VALUES ($a1, 0, 'chr1', 1000), ($a1, 1, 'chr2', 1000)"
    )
    _ <- run(s"INSERT INTO sequence (assembly_id, ordinal, name, length) VALUES ($a2, 0, 'chrX', 1000)")
    s1 <- long(s"SELECT id FROM sequence WHERE assembly_id = $a1 AND name = 'chr1'")
    s1b <- long(s"SELECT id FROM sequence WHERE assembly_id = $a1 AND name = 'chr2'")
    s2 <- long(s"SELECT id FROM sequence WHERE assembly_id = $a2")
    _ <- run(
      s"INSERT INTO annotation_set (assembly_id, slug, source, release, is_default) VALUES ($a1, 'set1', 'src', 'r1', true)"
    )
    set <- long(s"SELECT id FROM annotation_set WHERE assembly_id = $a1")
    _ <- run(
      s"INSERT INTO app_user (email, display_name, password_hash, status, terms_version, terms_accepted_at, created_at) VALUES ('a@example.org', 'Ann', $Hash, 'active', 'v1', $T, $T)"
    )
    u <- long("SELECT id FROM app_user WHERE email = 'a@example.org'")
  } yield Ids(u, a1, s1, s1b, a2, s2, set)

  private def withIds(body: (Transactor[IO], Ids) => IO[Any]): Transactor[IO] => IO[Any] =
    xa => setup.transact(xa).flatMap(ids => body(xa, ids))

  private def thread(
      ids: Ids,
      id: String = Thread1,
      status: String = "visible",
      count: Int = 1,
      preview: String = "'hello'",
      previewAuthor: String = "",
      feature: String = "NULL, NULL, NULL, NULL",
      created: String = T,
      activity: String = T
  ): String = {
    val pa = if (previewAuthor.nonEmpty) previewAuthor else if (preview == "NULL") "NULL" else ids.user.toString
    s"INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id, feature_set_id, feature_id, feature_part, feature_label) VALUES ($id, ${ids.user}, $created, $activity, '$status', $count, $preview, $pa, $feature)"
  }

  private def feat(ids: Ids, id: String = "'exon-1'", tpe: String = "'exon'", label: String = "'exon 1'"): String =
    s"${ids.set1}, $id, $tpe, $label"

  private def anchor(
      ids: Ids,
      thr: String = Thread1,
      asm: Option[Long] = None,
      seq: Option[Long] = None,
      span: String = "int8range(10, 20)",
      method: String = "original",
      current: Boolean = true,
      visible: Boolean = true
  ): String =
    s"INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible) VALUES ($thr, ${asm
        .getOrElse(ids.asm1)}, ${seq.getOrElse(ids.seq1)}, $span, '$method', $T, $current, $visible)"

  private def comment(
      ids: Ids,
      id: String = "'10000000-0000-0000-0000-000000000001'",
      thr: String = Thread1,
      body: String = "'hi'",
      status: String = "visible",
      hiddenAt: String = "NULL",
      deletedAt: String = "NULL"
  ): String =
    s"INSERT INTO comment (id, thread_id, author_id, body, status, created_at, hidden_at, deleted_at) VALUES ($id, $thr, ${ids.user}, $body, '$status', $T, $hiddenAt, $deletedAt)"

  private def cid(n: Int): String = f"'10000000-0000-0000-0000-$n%012d'"

  // ---- thread: visibility CHECK ----

  dbTest("thread: valid visible and deleted rows insert") {
    withIds { (xa, ids) =>
      accepts(xa)(thread(ids)) *>
        accepts(xa)(thread(ids, Thread2, status = "deleted", count = 0, preview = "NULL"))
    }
  }

  dbTest("thread: hidden thread has no visible comments and no preview") {
    withIds { (xa, ids) =>
      accepts(xa)(thread(ids, status = "hidden", count = 0, preview = "NULL")) *>
        rejects(xa, Check)(thread(ids, Thread2, status = "hidden", count = 1, preview = "NULL"))
    }
  }

  dbTest("thread: visible with count 0 rejected") {
    withIds((xa, ids) => rejectsConstraint(xa, Check, "thread_visible_iff_comments")(thread(ids, count = 0)))
  }

  dbTest("thread: count > 0 while deleted or hidden rejected") {
    withIds { (xa, ids) =>
      rejects(xa, Check)(thread(ids, status = "deleted", count = 1, preview = "NULL")) *>
        rejects(xa, Check)(thread(ids, status = "hidden", count = 2, preview = "NULL"))
    }
  }

  dbTest("thread: visible without a preview, or non-visible with a preview, rejected") {
    withIds { (xa, ids) =>
      rejects(xa, Check)(thread(ids, preview = "NULL")) *>
        rejects(xa, Check)(thread(ids, status = "deleted", count = 0, preview = "'x'"))
    }
  }

  dbTest("thread: preview without preview_author_id, and the reverse, rejected") {
    withIds { (xa, ids) =>
      rejects(xa, Check)(
        s"INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id) VALUES ($Thread1, ${ids.user}, $T, $T, 'visible', 1, 'x', NULL)"
      ) *> rejects(xa, Check)(
        s"INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id) VALUES ($Thread2, ${ids.user}, $T, $T, 'deleted', 0, NULL, ${ids.user})"
      )
    }
  }

  dbTest("thread: negative count, unknown status and activity before creation rejected") {
    withIds { (xa, ids) =>
      rejects(xa, Check)(thread(ids, status = "deleted", count = -1, preview = "NULL")) *>
        rejects(xa, Check)(thread(ids, status = "gone", count = 0, preview = "NULL")) *>
        rejects(xa, Check)(thread(ids, created = T2, activity = T))
    }
  }

  dbTest("thread: preview length 1..140 code points; astral characters count as 1") {
    withIds { (xa, ids) =>
      rejects(xa, Check)(thread(ids, preview = "''")) *>
        rejects(xa, Check)(thread(ids, preview = "repeat('a', 141)")) *>
        rejects(xa, Check)(thread(ids, preview = astral(141))) *>
        accepts(xa)(thread(ids, Thread1, preview = "repeat('a', 140)")) *>
        accepts(xa)(thread(ids, Thread2, preview = astral(140))) *>
        long("SELECT count(*) FROM thread WHERE char_length(preview) = 140").transact(xa).map(assertEquals(_, 2L))
    }
  }

  dbTest("thread: preview of 1 character accepted") {
    withIds((xa, ids) => accepts(xa)(thread(ids, preview = "'x'")))
  }

  // ---- thread: feature context ----

  dbTest("thread: complete feature context accepted; none accepted") {
    withIds { (xa, ids) =>
      accepts(xa)(thread(ids, feature = feat(ids))) *> accepts(xa)(thread(ids, Thread2))
    }
  }

  dbTest("thread: partial feature context rejected, whichever column is missing") {
    withIds { (xa, ids) =>
      val f = ids.set1
      List(
        "NULL, 'e', 'exon', 'l'",
        s"$f, NULL, 'exon', 'l'",
        s"$f, 'e', NULL, 'l'",
        s"$f, 'e', 'exon', NULL",
        s"$f, NULL, NULL, NULL",
        "NULL, NULL, NULL, 'l'"
      ).traverse_(f => rejectsConstraint(xa, Check, "thread_feature_context_complete")(thread(ids, feature = f)))
    }
  }

  dbTest("thread: feature_id pattern ^[!-~]{1,255}$ (length, space, non-ASCII)") {
    withIds { (xa, ids) =>
      def f(id: String) = thread(ids, feature = feat(ids, id = id))
      rejects(xa, Check)(f("''")) *>
        rejects(xa, Check)(f("repeat('a', 256)")) *>
        rejects(xa, Check)(f("'a b'")) *>
        rejects(xa, Check)(f("'caf' || chr(233)")) *>
        rejects(xa, Check)(f("'a' || chr(10)")) *>
        rejects(xa, Check)(f("'a' || chr(127)")) *>
        accepts(xa)(thread(ids, Thread1, feature = feat(ids, id = "repeat('a', 255)"))) *>
        accepts(xa)(thread(ids, Thread2, feature = feat(ids, id = "'!~'")))
    }
  }

  dbTest("thread: feature_part accepts gene, transcript, exon, intron and rejects anything else") {
    withIds { (xa, ids) =>
      def f(t: String) = thread(ids, feature = feat(ids, tpe = t))
      rejects(xa, Check)(f("'mRNA'")) *>
        rejects(xa, Check)(f("''")) *>
        rejects(xa, Check)(f("'Exon'")) *>
        rejects(xa, Check)(f("'cds'")) *>
        rejects(xa, Check)(f("'exon '")) *>
        accepts(xa)(thread(ids, Thread1, feature = feat(ids, tpe = "'gene'"))) *>
        accepts(xa)(thread(ids, Thread2, feature = feat(ids, tpe = "'transcript'"))) *>
        accepts(xa)(thread(ids, "'30000000-0000-0000-0000-000000000003'", feature = feat(ids, tpe = "'exon'"))) *>
        accepts(xa)(thread(ids, "'30000000-0000-0000-0000-000000000004'", feature = feat(ids, tpe = "'intron'")))
    }
  }

  dbTest("thread: feature_label length 1..200 code points; astral counts as 1") {
    withIds { (xa, ids) =>
      def f(l: String) = thread(ids, feature = feat(ids, label = l))
      rejects(xa, Check)(f("''")) *>
        rejects(xa, Check)(f("repeat('l', 201)")) *>
        rejects(xa, Check)(f(astral(201))) *>
        accepts(xa)(thread(ids, Thread1, feature = feat(ids, label = "repeat('l', 200)"))) *>
        accepts(xa)(thread(ids, Thread2, feature = feat(ids, label = astral(200))))
    }
  }

  dbTest("thread: feature_set_id must reference an annotation set") {
    withIds { (xa, ids) =>
      rejects(xa, ForeignKey)(thread(ids, feature = s"${ids.set1 + 1000}, 'e', 'exon', 'l'"))
    }
  }

  dbTest("thread: user and annotation set references are restricted") {
    withIds { (xa, ids) =>
      accepts(xa)(thread(ids, feature = feat(ids))) *>
        rejects(xa, ForeignKey)(s"DELETE FROM annotation_set WHERE id = ${ids.set1}") *>
        rejects(xa, ForeignKey)(s"DELETE FROM app_user WHERE id = ${ids.user}")
    }
  }

  dbTest("thread: created_by and preview_author_id must reference users") {
    withIds { (xa, ids) =>
      rejects(xa, ForeignKey)(thread(ids, previewAuthor = "-1")) *>
        rejects(xa, ForeignKey)(thread(ids).replace(s"VALUES ($Thread1, ${ids.user}", s"VALUES ($Thread1, -1"))
    }
  }

  // ---- anchor_version ----

  private def withThread(body: (Transactor[IO], Ids) => IO[Any]): Transactor[IO] => IO[Any] =
    withIds((xa, ids) => accepts(xa)(thread(ids)) *> body(xa, ids))

  dbTest("anchor: valid insert; boundaries [0,1) and large spans accepted") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids, span = "int8range(0, 1)", method = "liftover", current = false)) *>
        accepts(xa)(anchor(ids, span = "int8range(0, 9000000000)", method = "liftover", current = false)) *>
        accepts(xa)(anchor(ids))
    }
  }

  dbTest("anchor: empty, unbounded and negative spans rejected") {
    withThread { (xa, ids) =>
      List(
        "int8range(5, 5)",
        "'empty'::int8range",
        "int8range(NULL, 10)",
        "int8range(5, NULL)",
        "int8range(NULL, NULL)",
        "int8range(-1, 10)",
        "int8range(-10, -5)",
        "'(,)'::int8range"
      ).traverse_(s => rejectsConstraint(xa, Check, "anchor_span_bounded")(anchor(ids, span = s)))
    }
  }

  dbTest("anchor: an inclusive range is canonicalised to half-open") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids, span = "'[3,7]'::int8range")) *>
        long("SELECT upper(span) FROM anchor_version").transact(xa).map(assertEquals(_, 8L))
    }
  }

  dbTest("anchor: composite FK rejects a sequence from another assembly") {
    withThread { (xa, ids) =>
      rejects(xa, ForeignKey)(anchor(ids, asm = Some(ids.asm1), seq = Some(ids.seq2))) *>
        rejects(xa, ForeignKey)(anchor(ids, asm = Some(ids.asm2), seq = Some(ids.seq1))) *>
        accepts(xa)(anchor(ids, asm = Some(ids.asm2), seq = Some(ids.seq2)))
    }
  }

  dbTest("anchor: unknown thread, assembly or sequence rejected") {
    withThread { (xa, ids) =>
      rejects(xa, ForeignKey)(anchor(ids, thr = Thread2)) *>
        rejects(xa, ForeignKey)(anchor(ids, asm = Some(-1L))) *>
        rejects(xa, ForeignKey)(anchor(ids, seq = Some(-1L)))
    }
  }

  dbTest("anchor: a second current anchor on the same assembly is rejected (anchor_one_current)") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids)) *>
        rejectsConstraint(xa, Unique, "anchor_one_current")(
          anchor(ids, method = "liftover", seq = Some(ids.seq1b))
        )
    }
  }

  dbTest("anchor: a current anchor on another assembly is allowed; non-current duplicates are allowed") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids)) *>
        accepts(xa)(anchor(ids, asm = Some(ids.asm2), seq = Some(ids.seq2), method = "liftover")) *>
        accepts(xa)(anchor(ids, method = "liftover", current = false)) *>
        accepts(xa)(anchor(ids, method = "liftover", current = false, seq = Some(ids.seq1b)))
    }
  }

  dbTest("anchor: one current anchor per thread, not per assembly across threads") {
    withThread { (xa, ids) =>
      accepts(xa)(thread(ids, Thread2)) *> accepts(xa)(anchor(ids)) *> accepts(xa)(anchor(ids, thr = Thread2))
    }
  }

  dbTest("anchor: a second original anchor on a thread is rejected (anchor_one_original)") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids, current = false)) *>
        rejectsConstraint(xa, Unique, "anchor_one_original")(
          anchor(ids, asm = Some(ids.asm2), seq = Some(ids.seq2), current = false)
        )
    }
  }

  dbTest("anchor: method must be original or liftover") {
    withThread((xa, ids) => rejects(xa, Check)(anchor(ids, method = "guess")))
  }

  dbTest("anchor: ids are generated and increasing") {
    withThread { (xa, ids) =>
      accepts(xa)(anchor(ids, current = false)) *>
        accepts(xa)(anchor(ids, method = "liftover", current = false)) *>
        long("SELECT max(id) - min(id) FROM anchor_version").transact(xa).map(assertEquals(_, 1L))
    }
  }

  // ---- trigger ----

  private def visibleFlags(xa: Transactor[IO], thr: String = Thread1): IO[List[Boolean]] =
    Fragment
      .const(s"SELECT thread_visible FROM anchor_version WHERE thread_id = $thr ORDER BY id")
      .query[Boolean]
      .to[List]
      .transact(xa)

  private def threeAnchors(xa: Transactor[IO], ids: Ids): IO[Unit] =
    accepts(xa)(anchor(ids)) *>
      accepts(xa)(anchor(ids, asm = Some(ids.asm2), seq = Some(ids.seq2), method = "liftover")) *>
      accepts(xa)(anchor(ids, method = "liftover", current = false, seq = Some(ids.seq1b)))

  dbTest("trigger: a status change flips thread_visible on all of the thread's anchors, and back") {
    withThread { (xa, ids) =>
      threeAnchors(xa, ids) *>
        visibleFlags(xa).map(assertEquals(_, List(true, true, true))) *>
        accepts(xa)(
          s"UPDATE thread SET status = 'deleted', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = $Thread1"
        ) *>
        visibleFlags(xa).map(assertEquals(_, List(false, false, false))) *>
        accepts(xa)(
          s"UPDATE thread SET status = 'visible', comment_count = 1, preview = 'x', preview_author_id = ${ids.user} WHERE id = $Thread1"
        ) *>
        visibleFlags(xa).map(assertEquals(_, List(true, true, true)))
    }
  }

  dbTest("trigger: hidden also makes anchors not visible; hidden to deleted keeps them not visible") {
    withThread { (xa, ids) =>
      threeAnchors(xa, ids) *>
        accepts(xa)(
          s"UPDATE thread SET status = 'hidden', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = $Thread1"
        ) *>
        visibleFlags(xa).map(assertEquals(_, List(false, false, false))) *>
        accepts(xa)(s"UPDATE thread SET status = 'deleted' WHERE id = $Thread1") *>
        visibleFlags(xa).map(assertEquals(_, List(false, false, false)))
    }
  }

  dbTest("trigger: an update that does not change status leaves anchors alone") {
    withThread { (xa, ids) =>
      threeAnchors(xa, ids) *>
        // make the copies deliberately differ from the thread status so that an unwanted sync would show
        accepts(xa)("UPDATE anchor_version SET thread_visible = false") *>
        accepts(xa)(s"UPDATE thread SET status = 'visible' WHERE id = $Thread1") *>
        accepts(xa)(s"UPDATE thread SET last_activity_at = $T2, comment_count = 2 WHERE id = $Thread1") *>
        visibleFlags(xa).map(assertEquals(_, List(false, false, false)))
    }
  }

  dbTest("trigger: only the changed thread's anchors are touched") {
    withThread { (xa, ids) =>
      accepts(xa)(thread(ids, Thread2)) *> accepts(xa)(anchor(ids)) *> accepts(xa)(anchor(ids, thr = Thread2)) *>
        accepts(xa)(
          s"UPDATE thread SET status = 'deleted', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = $Thread1"
        ) *>
        visibleFlags(xa).map(assertEquals(_, List(false))) *>
        visibleFlags(xa, Thread2).map(assertEquals(_, List(true)))
    }
  }

  dbTest("trigger: a thread without anchors can change status") {
    withThread { (xa, _) =>
      accepts(xa)(
        s"UPDATE thread SET status = 'deleted', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = $Thread1"
      )
    }
  }

  // ---- comment ----

  private def withCommentThread(body: (Transactor[IO], Ids) => IO[Any]): Transactor[IO] => IO[Any] = withThread(body)

  dbTest("comment: valid visible, hidden and deleted rows insert") {
    withCommentThread { (xa, ids) =>
      accepts(xa)(comment(ids, cid(1))) *>
        accepts(xa)(comment(ids, cid(2), status = "hidden", hiddenAt = T)) *>
        accepts(xa)(comment(ids, cid(3), status = "deleted", deletedAt = T2)) *>
        accepts(xa)(comment(ids, cid(4), status = "deleted", hiddenAt = T, deletedAt = T2))
    }
  }

  dbTest("comment: body 1..10,000 characters; 10,001 rejected; astral characters count as 1") {
    withCommentThread { (xa, ids) =>
      rejects(xa, Check)(comment(ids, cid(1), body = "''")) *>
        rejects(xa, Check)(comment(ids, cid(1), body = "repeat('a', 10001)")) *>
        rejects(xa, Check)(comment(ids, cid(1), body = astral(10001))) *>
        accepts(xa)(comment(ids, cid(1), body = "'x'")) *>
        accepts(xa)(comment(ids, cid(2), body = "repeat('a', 10000)")) *>
        accepts(xa)(comment(ids, cid(3), body = astral(10000))) *>
        long("SELECT count(*) FROM comment WHERE char_length(body) = 10000").transact(xa).map(assertEquals(_, 2L))
    }
  }

  dbTest("comment: body is stored exactly as typed (whitespace, markup)") {
    withCommentThread { (xa, ids) =>
      val raw = " <script>alert(1)</script>\n\t**x** "
      accepts(xa)(comment(ids, cid(1), body = lit(raw))) *>
        sql"SELECT body FROM comment".query[String].unique.transact(xa).map(assertEquals(_, raw))
    }
  }

  dbTest("comment: unknown status rejected") {
    withCommentThread((xa, ids) => rejects(xa, Check)(comment(ids, status = "edited")))
  }

  dbTest("comment: deleted iff deleted_at") {
    withCommentThread { (xa, ids) =>
      rejectsConstraint(xa, Check, "comment_deleted_at")(comment(ids, cid(1), status = "deleted")) *>
        rejectsConstraint(xa, Check, "comment_deleted_at")(comment(ids, cid(2), deletedAt = T)) *>
        rejectsConstraint(xa, Check, "comment_deleted_at")(
          comment(ids, cid(3), status = "hidden", hiddenAt = T, deletedAt = T)
        )
    }
  }

  dbTest("comment: hidden requires hidden_at") {
    withCommentThread { (xa, ids) =>
      rejectsConstraint(xa, Check, "comment_hidden_at")(comment(ids, cid(1), status = "hidden")) *>
        accepts(xa)(comment(ids, cid(2), status = "hidden", hiddenAt = T))
    }
  }

  dbTest("comment: a hidden comment that is later deleted keeps hidden_at") {
    withCommentThread { (xa, ids) =>
      accepts(xa)(comment(ids, cid(1), status = "hidden", hiddenAt = T)) *>
        accepts(xa)(s"UPDATE comment SET status = 'deleted', deleted_at = $T2 WHERE id = ${cid(1)}") *>
        long("SELECT count(*) FROM comment WHERE hidden_at IS NOT NULL AND deleted_at IS NOT NULL")
          .transact(xa)
          .map(assertEquals(_, 1L))
    }
  }

  dbTest("comment: duplicate id, unknown thread and unknown author rejected") {
    withCommentThread { (xa, ids) =>
      accepts(xa)(comment(ids, cid(1))) *>
        rejects(xa, Unique)(comment(ids, cid(1))) *>
        rejects(xa, ForeignKey)(comment(ids, cid(2), thr = Thread2)) *>
        rejects(xa, ForeignKey)(comment(ids, cid(3)).replace(s", ${ids.user}, 'hi'", ", -1, 'hi'"))
    }
  }

  dbTest("comment: seq is generated, strictly increasing and cannot be supplied") {
    withCommentThread { (xa, ids) =>
      accepts(xa)(comment(ids, cid(9))) *> accepts(xa)(comment(ids, cid(3))) *> accepts(xa)(comment(ids, cid(5))) *>
        sql"SELECT id::text FROM comment ORDER BY seq".query[String].to[List].transact(xa).map { order =>
          assertEquals(order, List(9, 3, 5).map(n => cid(n).stripPrefix("'").stripSuffix("'")))
        } *>
        rejects(xa, "428C9")(
          s"INSERT INTO comment (id, seq, thread_id, author_id, body, status, created_at) VALUES (${cid(
              20
            )}, 1, $Thread1, ${ids.user}, 'x', 'visible', $T)"
        )
    }
  }

  dbTest("comment: seq is unique") {
    withCommentThread { (xa, ids) =>
      accepts(xa)(comment(ids, cid(1))) *> long(
        "SELECT count(*) FROM pg_indexes WHERE tablename = 'comment' AND indexdef ILIKE '%UNIQUE%(seq)%'"
      ).transact(xa).map(assertEquals(_, 1L))
    }
  }

  // ---- structural ----

  dbTest("expected indexes exist") { xa =>
    sql"SELECT indexname FROM pg_indexes WHERE schemaname = 'public'".query[String].to[Set].transact(xa).map { names =>
      List(
        "thread_created_by",
        "thread_preview_author_id",
        "thread_feature",
        "thread_activity",
        "anchor_one_current",
        "anchor_one_original",
        "anchor_thread_id",
        "anchor_region",
        "comment_thread",
        "comment_author_created"
      ).foreach(n => assert(names(n), s"missing index $n"))
    }
  }

  dbTest("no column in the comment tables defaults to now()") { xa =>
    sql"""SELECT count(*) FROM information_schema.columns
          WHERE table_schema = 'public' AND table_name IN ('thread','anchor_version','comment')
            AND column_default ILIKE '%now()%'""".query[Long].unique.transact(xa).map(assertEquals(_, 0L))
  }

  dbTest("thread_feature is a partial index on (feature_set_id, feature_id)") { xa =>
    sql"SELECT indexdef FROM pg_indexes WHERE indexname = 'thread_feature'".query[String].unique.transact(xa).map { d =>
      assert(d.contains("(feature_set_id, feature_id)"), d)
      assert(d.contains("WHERE (feature_set_id IS NOT NULL)"), d)
    }
  }

  // ---- plan sanity ----

  private def explain(xa: Transactor[IO], sql: String): IO[String] =
    Fragment.const(s"EXPLAIN $sql").query[String].to[List].transact(xa).map(_.mkString("\n"))

  // Literals are cast to bigint because doobie binds Long; an int4 literal would drop sequence_id to a filter.
  dbTest("plan: the region query uses anchor_region with sequence_id in the index condition") {
    withThread { (xa, ids) =>
      val bulk =
        s"""INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible)
           SELECT $Thread1, ${ids.asm1}, ${ids.seq1}, int8range(g * 5, g * 5 + 3), 'liftover', $T, false, false
           FROM generate_series(1, 3000) g"""
      // Real rows on both sequences, so the planner has something to choose between.
      val bulkCurrent =
        s"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id)
           SELECT ('20000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, ${ids.user}, $T, $T, 'visible', 1, 'p', ${ids.user}
           FROM generate_series(1, 5000) g"""
      val bulkAnchors =
        s"""INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible)
           SELECT ('20000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, ${ids.asm1},
                  CASE WHEN g % 2 = 0 THEN ${ids.seq1} ELSE ${ids.seq1b} END,
                  int8range(g * 10, g * 10 + 5), 'original', $T, true, true
           FROM generate_series(1, 5000) g"""
      accepts(xa)(bulk) *> accepts(xa)(bulkCurrent) *> accepts(xa)(bulkAnchors) *> accepts(xa)(
        "ANALYZE anchor_version"
      ) *>
        accepts(xa)("ANALYZE thread") *>
        explain(
          xa,
          s"SELECT a.thread_id FROM anchor_version a WHERE a.is_current AND a.thread_visible AND a.sequence_id = ${ids.seq1}::bigint AND a.span && int8range(1000::bigint, 1100::bigint)"
        ).map { plan =>
          assert(plan.contains("anchor_region"), plan)
          val cond = plan.linesIterator.find(_.contains("Index Cond")).getOrElse(fail(s"no index condition in:\n$plan"))
          assert(cond.contains("sequence_id"), plan)
          assert(cond.contains("span"), plan)
        }
    }
  }

  dbTest("plan: thread_feature is usable for WHERE feature_set_id = ? AND feature_id = ?") {
    withIds { (xa, ids) =>
      val bulk =
        s"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id,
                                feature_set_id, feature_id, feature_part, feature_label)
           SELECT ('30000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, ${ids.user}, $T, $T, 'visible', 1, 'p', ${ids.user},
                  ${ids.set1}, 'f' || (g % 500), 'exon', 'l'
           FROM generate_series(1, 5000) g"""
      accepts(xa)(bulk) *> accepts(xa)("ANALYZE thread") *>
        explain(
          xa,
          s"SELECT id FROM thread WHERE feature_set_id = ${ids.set1}::bigint AND feature_id = 'f7'"
        ).map(plan => assert(plan.contains("thread_feature"), plan)) *>
        long(s"SELECT count(*) FROM thread WHERE feature_set_id = ${ids.set1} AND feature_id = 'f7'")
          .transact(xa)
          .map(assertEquals(_, 10L))
    }
  }

  // ---- the DB never rejects what the domain accepts, at the boundaries ----

  dbTest("domain boundaries: 10,000 astral body, 140 astral preview, 200 label, 255-char identifier all fit") {
    withIds { (xa, ids) =>
      accepts(xa)(
        thread(
          ids,
          preview = astral(140),
          feature = feat(ids, id = "repeat('~', 255)", tpe = "'intron'", label = astral(200))
        )
      ) *> accepts(xa)(comment(ids, cid(1), body = astral(10000))) *>
        accepts(xa)(comment(ids, cid(2), body = "repeat(chr(10) || 'x' || chr(9), 3333) || 'y'"))
    }
  }

  // ---- char_length agrees with the code-point count ----

  dbTest("char_length counts code points, like the domain, on generated strings") { xa =>
    val rnd = new scala.util.Random(20261206L)
    val pieces = Vector("a", "Z", "é", "日", "😁", "🧬", " ", "\n")
    val inputs = List.fill(300)(Vector.fill(rnd.nextInt(30))(pieces(rnd.nextInt(pieces.size))).mkString)
    (inputs :+ "😁" * 140).traverse_ { s =>
      sql"SELECT char_length($s)".query[Int].unique.transact(xa).map { n =>
        assertEquals(n, s.codePointCount(0, s.length))
      }
    }
  }
}
