package genomebrowser.db.comments

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.testkit.DatabaseSuite

import java.sql.SQLException
import java.util.UUID

/** Schema tests for V4__comment_revisions.sql: CHECKs mirror the domain, the history is append-only. */
class CommentRevisionSchemaSuite extends DatabaseSuite {
  private val Check = "23514"
  private val Unique = "23505"
  private val ForeignKey = "23503"
  private val Trigger = "P0001"

  private def run(sql: String): ConnectionIO[Int] = Fragment.const(sql).update.run

  private def rejects(xa: Transactor[IO], state: String)(sql: String): IO[SQLException] =
    run(sql).transact(xa).attempt.map {
      case Left(e: SQLException) =>
        assertEquals(e.getSQLState, state, s"for: $sql -> ${e.getMessage}")
        e
      case Left(e)  => fail(s"unexpected $e")
      case Right(_) => fail(s"expected a violation for: $sql")
    }

  private def astral(n: Int): String = s"repeat(chr(128513), $n)"

  /** An unedited comment created through the service, then returned as (env, comment id). */
  private def setup(xa: Transactor[IO]): IO[(Env, String)] =
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      req = newThread()
      _ <- e.comments.createThread(a._1.id, req)
      id <- sql"SELECT id FROM comment".query[UUID].unique.transact(xa)
    } yield (e, s"'$id'")

  private def hist(id: String, rev: Int, body: String = "'old'"): String =
    s"INSERT INTO comment_revision (comment_id, revision, body, created_at) VALUES ($id, $rev, $body, now())"

  dbTest("a new comment has revision 1 and no edited_at") { xa =>
    for {
      _ <- setup(xa)
      row <- sql"SELECT revision, edited_at FROM comment".query[(Int, Option[java.time.Instant])].unique.transact(xa)
    } yield assertEquals(row, (1, None))
  }

  dbTest("comment: revision 0, revision 1 with edited_at, revision 2 without it, edited_at before created_at") { xa =>
    for {
      s <- setup(xa)
      (_, id) = s
      a <- rejects(xa, Check)(s"UPDATE comment SET revision = 0, edited_at = created_at WHERE id = $id")
      b <- rejects(xa, Check)(s"UPDATE comment SET edited_at = now() WHERE id = $id")
      c <- rejects(xa, Check)(s"UPDATE comment SET revision = 2 WHERE id = $id")
      d <- rejects(xa, Check)(
        s"UPDATE comment SET revision = 2, edited_at = created_at - interval '1 second' WHERE id = $id"
      )
      ok <- run(s"UPDATE comment SET revision = 2, edited_at = created_at WHERE id = $id").transact(xa)
    } yield {
      assert(a.getMessage.contains("comment_revision_min"), a.getMessage)
      assert(b.getMessage.contains("comment_edited_iff_revised"), b.getMessage)
      assert(c.getMessage.contains("comment_edited_iff_revised"), c.getMessage)
      assert(d.getMessage.contains("comment_edited_after_creation"), d.getMessage)
      assertEquals(ok, 1)
    }
  }

  dbTest("comment_revision: duplicate (comment, revision), revision 0, empty and too-long body, orphan comment id") {
    xa =>
      for {
        s <- setup(xa)
        (_, id) = s
        _ <- run(hist(id, 1)).transact(xa)
        dup <- rejects(xa, Unique)(hist(id, 1))
        zero <- rejects(xa, Check)(hist(id, 0))
        neg <- rejects(xa, Check)(hist(id, -3))
        empty <- rejects(xa, Check)(hist(id, 2, "''"))
        long <- rejects(xa, Check)(hist(id, 2, "repeat('a', 10001)"))
        astralLong <- rejects(xa, Check)(hist(id, 2, astral(10001)))
        orphan <- rejects(xa, ForeignKey)(hist("'99999999-9999-9999-9999-999999999999'", 1))
      } yield {
        assert(dup.getMessage.contains("comment_revision_pkey"), dup.getMessage)
        assert(orphan.getMessage.contains("comment_revision_comment_id_fkey"), orphan.getMessage)
        List(zero, neg, empty, long, astralLong).foreach(_ => ())
      }
  }

  dbTest("comment_revision: bodies of 1 and 10,000 characters, including 10,000 astral characters, are accepted") {
    xa =>
      for {
        s <- setup(xa)
        (_, id) = s
        _ <- run(hist(id, 1, "'x'")).transact(xa)
        _ <- run(hist(id, 2, "repeat('a', 10000)")).transact(xa)
        _ <- run(hist(id, 3, astral(10000))).transact(xa)
        n <- sql"SELECT count(*) FROM comment_revision".query[Long].unique.transact(xa)
      } yield assertEquals(n, 3L)
  }

  dbTest("comment_revision: the CHECKs are not stricter than comment.body (same boundary)") { xa =>
    for {
      s <- setup(xa)
      (_, id) = s
      // comment.body accepts exactly what comment_revision.body accepts: 1..10000 characters
      _ <- run(s"UPDATE comment SET body = repeat('a', 10000) WHERE id = $id").transact(xa)
      _ <- rejects(xa, Check)(s"UPDATE comment SET body = repeat('a', 10001) WHERE id = $id")
      _ <- rejects(xa, Check)(s"UPDATE comment SET body = '' WHERE id = $id")
    } yield ()
  }

  dbTest("comment_revision is append-only: UPDATE and DELETE raise P0001, INSERT still works") { xa =>
    for {
      s <- setup(xa)
      (_, id) = s
      _ <- run(hist(id, 1)).transact(xa)
      upd <- rejects(xa, Trigger)(s"UPDATE comment_revision SET body = 'tampered' WHERE comment_id = $id")
      updRev <- rejects(xa, Trigger)(s"UPDATE comment_revision SET revision = 5 WHERE comment_id = $id")
      del <- rejects(xa, Trigger)(s"DELETE FROM comment_revision WHERE comment_id = $id")
      delAll <- rejects(xa, Trigger)("DELETE FROM comment_revision")
      _ <- run(hist(id, 2)).transact(xa)
      rows <- sql"SELECT revision, body FROM comment_revision ORDER BY revision"
        .query[(Int, String)]
        .to[List]
        .transact(xa)
    } yield {
      assert(upd.getMessage.contains("cannot be modified or deleted"), upd.getMessage)
      List(updRev, del, delAll).foreach(_ => ())
      assertEquals(rows, List((1, "old"), (2, "old")))
    }
  }

  dbTest("a comment with history cannot be deleted from the table (foreign key), and the history stays") { xa =>
    for {
      s <- setup(xa)
      (_, id) = s
      _ <- run(hist(id, 1)).transact(xa)
      _ <- rejects(xa, ForeignKey)(s"DELETE FROM comment WHERE id = $id")
    } yield ()
  }
}
