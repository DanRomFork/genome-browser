package genomebrowser.db.comments

import cats.effect.IO
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*
import scala.jdk.DurationConverters.*

/** Service tests of reply and author delete (B4.4). */
class ReplyDeleteSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def reqOf(text: String, id: UUID = UUID.randomUUID()): NewReply =
    NewReply(CommentId(id), CommentBody.from(text).fold(e => fail(e.message), identity))

  private def created(r: ReplyResult): CommentView = r match {
    case ReplyResult.Created(c) => c
    case other                  => fail(s"expected Created, got $other")
  }

  private case class ThreadRow(
      status: String,
      count: Int,
      preview: Option[String],
      previewAuthor: Option[Long],
      last: Instant
  )

  private def threadRow(e: Env, id: ThreadId): IO[ThreadRow] =
    sql"SELECT status, comment_count, preview, preview_author_id, last_activity_at FROM thread WHERE id = ${id.value}"
      .query[(String, Int, Option[String], Option[Long], Instant)]
      .map(ThreadRow.tupled)
      .unique
      .transact(e.xa)

  private def commentRow(e: Env, id: CommentId): IO[(String, Option[Instant], Option[Instant])] =
    sql"SELECT status, deleted_at, hidden_at FROM comment WHERE id = ${id.value}"
      .query[(String, Option[Instant], Option[Instant])]
      .unique
      .transact(e.xa)

  private def comments(e: Env): IO[Long] = e.n("SELECT count(*) FROM comment")

  /** Ann opens a thread; returns env, ann, bob, thread. */
  private def setup(xa: doobie.Transactor[IO]) =
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      req = newThread(body = "opening")
      _ <- e.comments.createThread(a._1.id, req)
    } yield (e, a._1, b._1, req.id)

  dbTest("reply Created: row, counts, last_activity moves, preview and author unchanged") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      _ <- e.clock.advance(5.minutes.toJava)
      r = reqOf("a reply")
      res <- e.comments.reply(bob.id, th, r)
      row <- threadRow(e, th)
      now <- e.clock.now
      stored <- sql"SELECT body, author_id, thread_id, status, created_at FROM comment WHERE id = ${r.id.value}"
        .query[(String, Long, UUID, String, Instant)]
        .unique
        .transact(xa)
      inv <- e.invariants
    } yield {
      val v = created(res)
      assertEquals(v.id, r.id)
      assertEquals(v.body.map(_.value), Some("a reply"))
      assertEquals(v.author, Some(Author.Named(bob.displayName)))
      assert(v.mine)
      assertEquals(v.status, CommentStatus.Visible)
      assertEquals(stored, ("a reply", bob.id.value, th.value, "visible", now))
      assertEquals(row.count, 2)
      assertEquals(row.last, now)
      assertEquals(row.preview, Some("opening"))
      assertEquals(row.previewAuthor, Some(ann.id.value))
      assertEquals(inv, Nil)
    }
  }

  dbTest("reply Replayed: no new row, thread unchanged, same view") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th) = st
      r = reqOf("a reply")
      first <- e.comments.reply(bob.id, th, r)
      before <- comments(e)
      _ <- e.clock.advance(1.hour.toJava)
      rowBefore <- threadRow(e, th)
      second <- e.comments.reply(bob.id, th, r)
      after <- comments(e)
      rowAfter <- threadRow(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(second, ReplyResult.Replayed(created(first)))
      assertEquals(before, after)
      assertEquals(rowBefore, rowAfter)
      assertEquals(inv, Nil)
    }
  }

  dbTest("reply Conflict: different body, author, or thread; nothing written") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      other = newThread()
      _ <- e.comments.createThread(ann.id, other)
      r = reqOf("a reply")
      _ <- e.comments.reply(bob.id, th, r)
      n0 <- comments(e)
      body <- e.comments.reply(bob.id, th, reqOf("different", r.id.value))
      author <- e.comments.reply(ann.id, th, r)
      thread <- e.comments.reply(bob.id, other.id, r)
      n1 <- comments(e)
      inv <- e.invariants
    } yield {
      assertEquals((body, author, thread), (ReplyResult.Conflict, ReplyResult.Conflict, ReplyResult.Conflict))
      assertEquals(n0, n1)
      assertEquals(inv, Nil)
    }
  }

  dbTest("reply: a comment id equal to a thread's opening comment id by another author is Conflict") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      opening <- sql"SELECT id, body FROM comment WHERE thread_id = ${th.value}"
        .query[(UUID, String)]
        .unique
        .transact(xa)
      res <- e.comments.reply(bob.id, th, reqOf(opening._2, opening._1))
      same <- e.comments.reply(ann.id, th, reqOf(opening._2, opening._1))
    } yield {
      assertEquals(res, ReplyResult.Conflict)
      assert(same.isInstanceOf[ReplyResult.Replayed], same.toString) // the author replaying the opening body
    }
  }

  dbTest("reply ThreadNotFound and NotSignedIn write nothing") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th) = st
      n0 <- comments(e)
      missing <- e.comments.reply(bob.id, ThreadId(UUID.randomUUID()), reqOf("x"))
      nobody <- e.comments.reply(UserId(999999L), th, reqOf("x"))
      n1 <- comments(e)
    } yield {
      assertEquals(missing, ReplyResult.ThreadNotFound)
      assertEquals(nobody, ReplyResult.NotSignedIn)
      assertEquals(n0, n1)
    }
  }

  dbTest("reply NotSignedIn for a deleted account") { xa =>
    for {
      st <- setup(xa)
      (e, _, _, th) = st
      c <- e.user("carl@example.org", "Carl")
      _ <- e.accounts.deleteAccount(AuthenticatedUser(c._1, c._2.hash), Pw)
      res <- e.comments.reply(c._1.id, th, reqOf("x"))
    } yield assertEquals(res, ReplyResult.NotSignedIn)
  }

  dbTest("reply ThreadGone on a hidden or deleted thread, whatever the body; known id too") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      known = reqOf("known")
      _ <- e.comments.reply(bob.id, th, known)
      hid = newThread()
      del = newThread()
      _ <- e.comments.createThread(ann.id, hid)
      _ <- e.comments.createThread(ann.id, del)
      hidC <- sql"SELECT id FROM comment WHERE thread_id = ${hid.id.value}".query[UUID].unique.transact(xa)
      delC <- sql"SELECT id FROM comment WHERE thread_id = ${del.id.value}".query[UUID].unique.transact(xa)
      _ <- e.setStatus(CommentId(hidC), "hidden")
      _ <- e.comments.deleteComment(ann.id, CommentId(delC))
      n0 <- comments(e)
      a <- e.comments.reply(bob.id, hid.id, reqOf("x"))
      b <- e.comments.reply(bob.id, del.id, reqOf("x"))
      c <- e.comments.reply(ann.id, del.id, reqOf("y"))
      n1 <- comments(e)
      inv <- e.invariants
    } yield {
      assertEquals(List(a, b, c), List.fill(3)(ReplyResult.ThreadGone))
      assertEquals(n0, n1)
      assertEquals(inv, Nil)
    }
  }

  dbTest("reply CommentGone: replay after the comment was deleted or hidden") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th) = st
      r1 = reqOf("one")
      r2 = reqOf("two")
      _ <- e.comments.reply(bob.id, th, r1)
      _ <- e.comments.reply(bob.id, th, r2)
      _ <- e.comments.deleteComment(bob.id, r1.id)
      _ <- e.setStatus(r2.id, "hidden")
      a <- e.comments.reply(bob.id, th, r1)
      b <- e.comments.reply(bob.id, th, r2)
      conflict <- e.comments.reply(bob.id, th, reqOf("other", r1.id.value))
      inv <- e.invariants
    } yield {
      assertEquals((a, b), (ReplyResult.CommentGone, ReplyResult.CommentGone))
      assertEquals(conflict, ReplyResult.Conflict)
      assertEquals(inv, Nil)
    }
  }

  // delete ----------------------------------------------------------------------------------------------------

  dbTest("delete Deleted: status, deleted_at set, last_activity unchanged, counts drop; repeat writes nothing") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th) = st
      r = reqOf("a reply")
      _ <- e.comments.reply(bob.id, th, r)
      before <- threadRow(e, th)
      _ <- e.clock.advance(1.hour.toJava)
      now <- e.clock.now
      d1 <- e.comments.deleteComment(bob.id, r.id)
      row1 <- commentRow(e, r.id)
      t1 <- threadRow(e, th)
      _ <- e.clock.advance(1.hour.toJava)
      d2 <- e.comments.deleteComment(bob.id, r.id)
      row2 <- commentRow(e, r.id)
      t2 <- threadRow(e, th)
      inv <- e.invariants
    } yield {
      assertEquals((d1, d2), (DeleteCommentResult.Deleted, DeleteCommentResult.Deleted))
      assertEquals(row1, ("deleted", Some(now), None))
      assertEquals(row2, row1) // deleted_at not rewritten
      assertEquals(t1, before.copy(count = 1))
      assertEquals(t2, t1)
      assertEquals(inv, Nil)
    }
  }

  dbTest("delete: a hidden comment later deleted keeps hidden_at") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th) = st
      r = reqOf("a reply")
      _ <- e.comments.reply(bob.id, th, r)
      _ <- e.setStatus(r.id, "hidden")
      d <- e.comments.deleteComment(bob.id, r.id)
      row <- commentRow(e, r.id)
      inv <- e.invariants
    } yield {
      assertEquals(d, DeleteCommentResult.Deleted)
      assertEquals(row._1, "deleted")
      assert(row._2.isDefined && row._3.isDefined, row.toString)
      assertEquals(inv, Nil)
    }
  }

  dbTest("delete NotAuthor, NotFound, NotSignedIn write nothing; deleted user's comment deletable by nobody") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      dora <- e.user("dora@example.org", "Dora")
      rd = reqOf("dora says")
      _ <- e.comments.reply(dora._1.id, th, rd)
      r = reqOf("a reply")
      _ <- e.comments.reply(bob.id, th, r)
      notAuthor <- e.comments.deleteComment(ann.id, r.id)
      missing <- e.comments.deleteComment(bob.id, CommentId(UUID.randomUUID()))
      nobody <- e.comments.deleteComment(UserId(999999L), r.id)
      _ <- e.accounts.deleteAccount(AuthenticatedUser(dora._1, dora._2.hash), Pw)
      byDeleted <- e.comments.deleteComment(dora._1.id, rd.id)
      byOther <- e.comments.deleteComment(ann.id, rd.id)
      row <- commentRow(e, rd.id)
      inv <- e.invariants
    } yield {
      assertEquals(notAuthor, DeleteCommentResult.NotAuthor)
      assertEquals(missing, DeleteCommentResult.NotFound)
      assertEquals(nobody, DeleteCommentResult.NotSignedIn)
      assertEquals(byDeleted, DeleteCommentResult.NotSignedIn)
      assertEquals(byOther, DeleteCommentResult.NotAuthor)
      assertEquals(row._1, "visible")
      assertEquals(inv, Nil)
    }
  }

  dbTest("deleting the opening comment moves preview and author to the next visible comment") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      opening <- sql"SELECT id FROM comment WHERE thread_id = ${th.value}".query[UUID].unique.transact(xa)
      _ <- e.comments.reply(bob.id, th, reqOf("  second   one "))
      d <- e.comments.deleteComment(ann.id, CommentId(opening))
      row <- threadRow(e, th)
      shown <- e.repo.thread(th, None)
      inv <- e.invariants
    } yield {
      assertEquals(d, DeleteCommentResult.Deleted)
      assertEquals(
        (row.status, row.count, row.preview, row.previewAuthor),
        ("visible", 1, Some("second one"), Some(bob.id.value))
      )
      shown match {
        case ThreadLookup.Found(t) =>
          assertEquals(t.comments.map(_.status), List(CommentStatus.Deleted, CommentStatus.Visible))
          assertEquals(t.comments.head.body, None)
        case other => fail(s"$other")
      }
      assertEquals(inv, Nil)
    }
  }

  dbTest("deleting the last visible comment deletes the thread; anchors hidden; GET Gone; replies Gone") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      opening <- sql"SELECT id FROM comment WHERE thread_id = ${th.value}".query[UUID].unique.transact(xa)
      r = reqOf("reply")
      _ <- e.comments.reply(bob.id, th, r)
      _ <- e.comments.deleteComment(bob.id, r.id)
      mid <- threadRow(e, th)
      _ <- e.comments.deleteComment(ann.id, CommentId(opening))
      row <- threadRow(e, th)
      vis <- sql"SELECT thread_visible FROM anchor_version WHERE thread_id = ${th.value}"
        .query[Boolean]
        .to[List]
        .transact(xa)
      shown <- e.repo.thread(th, Some(ann.id))
      again <- e.comments.reply(bob.id, th, reqOf("later"))
      replay <- e.comments.reply(bob.id, th, r)
      inv <- e.invariants
    } yield {
      assertEquals(mid.status, "visible")
      assertEquals((row.status, row.count, row.preview, row.previewAuthor), ("deleted", 0, None, None))
      assertEquals(vis, List(false))
      assertEquals(shown, ThreadLookup.Gone)
      assertEquals(again, ReplyResult.ThreadGone)
      assertEquals(replay, ReplyResult.CommentGone)
      assertEquals(inv, Nil)
    }
  }

  dbTest("a hidden sibling keeps the thread hidden when the last visible comment is deleted") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th) = st
      r = reqOf("reply")
      _ <- e.comments.reply(bob.id, th, r)
      _ <- e.setStatus(r.id, "hidden")
      opening <- sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
        .query[UUID]
        .unique
        .transact(xa)
      _ <- e.comments.deleteComment(ann.id, CommentId(opening))
      row <- threadRow(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(row.status, "hidden")
      assertEquals(inv, Nil)
    }
  }
}
