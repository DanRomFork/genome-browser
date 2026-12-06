package genomebrowser.db.comments

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import doobie.munit.analysisspec.IOChecker
import doobie.postgres.implicits.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** B4.7: moderation hide. */
class CommentAdminSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  override def munitIOTimeout: FiniteDuration = 3.minutes

  test("check markHidden")(check(CommentSql.markHidden(UUID.randomUUID(), Instant.parse("2026-12-06T10:00:00Z"))))

  private def admin(e: Env): CommentAdmin[IO] = CommentAdmin.database[IO](e.xa, e.clock.now)

  private def row(e: Env, id: CommentId) =
    sql"SELECT status, hidden_at, deleted_at FROM comment WHERE id = ${id.value}"
      .query[(String, Option[Instant], Option[Instant])]
      .unique
      .transact(e.xa)

  private def thread(e: Env, id: ThreadId) =
    sql"SELECT status, comment_count, preview, preview_author_id FROM thread WHERE id = ${id.value}"
      .query[(String, Int, Option[String], Option[Long])]
      .unique
      .transact(e.xa)

  private def firstComment(e: Env, th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(e.xa)
      .map(CommentId(_))

  private def setup(xa: Transactor[IO]) =
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      req = newThread(body = "opening")
      _ <- e.comments.createThread(a._1.id, req)
      first <- firstComment(e, req.id)
    } yield (e, a._1, b._1, req.id, first)

  dbTest("hide: Hidden with hidden_at set; the thread stays visible while another visible comment exists") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, b, th, first) = st0
      second <- e.addComment(th, b.id, "second")
      r <- admin(e).hide(second)
      c <- row(e, second)
      t <- thread(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(r, HideCommentResult.Hidden(ThreadStatus.Visible))
      assertEquals(c._1, "hidden")
      assertEquals(c._2, Some(Instant.parse("2026-12-06T10:00:00Z")))
      assertEquals(c._3, None)
      assertEquals((t._1, t._2, t._3), ("visible", 1, Some("opening")))
      assertEquals(inv, Nil)
      assert(first != second)
    }
  }

  dbTest("hide: hiding the first comment moves preview and preview author to the next visible one") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, b, th, first) = st0
      _ <- e.addComment(th, b.id, "second")
      r <- admin(e).hide(first)
      t <- thread(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(r, HideCommentResult.Hidden(ThreadStatus.Visible))
      assertEquals(t, ("visible", 1, Some("second"), Some(b.id.value)))
      assertEquals(inv, Nil)
    }
  }

  dbTest("hide: the last visible comment hides the thread, anchors, GET (Gone) and markers") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, b, th, first) = st0
      second <- e.addComment(th, b.id, "second")
      r1 <- admin(e).hide(first)
      before <- e.repo.thread(th, None)
      r2 <- admin(e).hide(second)
      after <- e.repo.thread(th, None)
      t <- thread(e, th)
      vis <- sql"SELECT thread_visible FROM anchor_version WHERE thread_id = ${th.value}"
        .query[Boolean]
        .to[List]
        .transact(xa)
      ms <- e.repo.markers(
        Accession.from(Asm).toOption.get,
        SequenceName.from(Seq1).toOption.get,
        0,
        1000
      )
      inv <- e.invariants
    } yield {
      assertEquals(r1, HideCommentResult.Hidden(ThreadStatus.Visible))
      assert(before.isInstanceOf[ThreadLookup.Found])
      assertEquals(r2, HideCommentResult.Hidden(ThreadStatus.Hidden))
      assertEquals(after, ThreadLookup.Gone)
      assertEquals(t._1, "hidden")
      assertEquals(t._2, 0)
      assertEquals(vis, List(false))
      assertEquals(ms, MarkersResult.Threads(Nil))
      assertEquals(inv, Nil)
    }
  }

  dbTest("hide: repeating is AlreadyHidden, writes nothing and keeps hidden_at") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, _, th, first) = st0
      r1 <- admin(e).hide(first)
      c1 <- row(e, first)
      _ <- e.clock.advance(java.time.Duration.ofHours(1))
      r2 <- admin(e).hide(first)
      c2 <- row(e, first)
      t <- thread(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(r1, HideCommentResult.Hidden(ThreadStatus.Hidden))
      assertEquals(r2, HideCommentResult.AlreadyHidden(ThreadStatus.Hidden))
      assertEquals(c2, c1)
      assertEquals(t._1, "hidden")
      assertEquals(inv, Nil)
    }
  }

  dbTest("hide: AlreadyHidden reports the thread's current status (visible when others remain)") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, b, th, first) = st0
      _ <- e.addComment(th, b.id, "second")
      _ <- admin(e).hide(first)
      r <- admin(e).hide(first)
    } yield assertEquals(r, HideCommentResult.AlreadyHidden(ThreadStatus.Visible))
  }

  dbTest("hide: a deleted comment gives IsDeleted and stays deleted") { xa =>
    for {
      st0 <- setup(xa)
      (e, a, _, th, first) = st0
      _ <- e.comments.deleteComment(a.id, first)
      before <- row(e, first)
      r <- admin(e).hide(first)
      after <- row(e, first)
      t <- thread(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(r, HideCommentResult.IsDeleted)
      assertEquals(after, before)
      assertEquals(after._1, "deleted")
      assertEquals(after._2, None)
      assertEquals(t._1, "deleted")
      assertEquals(inv, Nil)
    }
  }

  dbTest("hide: an unknown id is NotFound and writes nothing") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, _, th, _) = st0
      r <- admin(e).hide(CommentId(UUID.randomUUID()))
      t <- thread(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(r, HideCommentResult.NotFound)
      assertEquals(t._1, "visible")
      assertEquals(inv, Nil)
    }
  }

  dbTest("hide: a hidden comment is a placeholder in the thread when a visible one follows") { xa =>
    for {
      st0 <- setup(xa)
      (e, _, b, th, first) = st0
      _ <- e.addComment(th, b.id, "second")
      _ <- admin(e).hide(first)
      d <- e.repo.thread(th, None)
    } yield d match {
      case ThreadLookup.Found(x) =>
        assertEquals(x.comments.map(_.status), List(CommentStatus.Hidden, CommentStatus.Visible))
        assertEquals(x.comments.head.body, None)
      case other => fail(other.toString)
    }
  }
}
