package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.{Duration, Instant}
import java.util.UUID
import scala.concurrent.duration.*

/** B5.1a: editing a comment in the database layer. */
class EditCommentSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private def edit(text: String, expected: Int): CommentEdit =
    CommentEdit.from(text, expected).fold(es => fail(es.toString), identity)

  private def reqOf(text: String, id: UUID = UUID.randomUUID()): NewReply =
    NewReply(CommentId(id), CommentBody.from(text).fold(e => fail(e.message), identity))

  private def edited(r: EditCommentResult): CommentView = r match {
    case EditCommentResult.Edited(c) => c
    case other                       => fail(s"expected Edited, got $other")
  }

  private def openingId(e: Env, th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(e.xa)
      .map(CommentId(_))

  private def history(e: Env, id: CommentId): IO[List[(Int, String, Instant)]] =
    sql"SELECT revision, body, created_at FROM comment_revision WHERE comment_id = ${id.value} ORDER BY revision"
      .query[(Int, String, Instant)]
      .to[List]
      .transact(e.xa)

  private def current(e: Env, id: CommentId): IO[(String, Int, Option[Instant])] =
    sql"SELECT body, revision, edited_at FROM comment WHERE id = ${id.value}"
      .query[(String, Int, Option[Instant])]
      .unique
      .transact(e.xa)

  private def threadRow(e: Env, th: ThreadId) =
    sql"SELECT status, comment_count, preview, preview_author_id, last_activity_at FROM thread WHERE id = ${th.value}"
      .query[(String, Int, Option[String], Option[Long], Instant)]
      .unique
      .transact(e.xa)

  /** Ann opens a thread with "opening"; Bob replies "bob reply" later. Returns env, ann, bob, thread, opening id. */
  private def setup(xa: doobie.Transactor[IO]) =
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      req = newThread(body = "opening")
      _ <- e.comments.createThread(a._1.id, req)
      op <- openingId(e, req.id)
    } yield (e, a._1, b._1, req.id, op)

  dbTest("Edited: revision 2, edited_at now, previous body archived with the comment's created_at") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      created <- e.clock.now
      _ <- e.clock.advance(Duration.ofMinutes(10))
      now <- e.clock.now
      res <- e.comments.editComment(ann.id, op, edit("opening, fixed", 1))
      cur <- current(e, op)
      h <- history(e, op)
      inv <- e.invariants
    } yield {
      val v = edited(res)
      assertEquals(v.revision.map(_.value), Some(2))
      assertEquals(v.editedAt, Some(now))
      assertEquals(v.body.map(_.value), Some("opening, fixed"))
      assert(v.mine)
      assertEquals(cur, ("opening, fixed", 2, Some(now)))
      assertEquals(h, List((1, "opening", created)))
      assertEquals(inv, Nil)
    }
  }

  dbTest("several edits build a history 1..n with each version's write time") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      t0 <- e.clock.now
      _ <- e.clock.advance(Duration.ofMinutes(1))
      t1 <- e.clock.now
      _ <- e.comments.editComment(ann.id, op, edit("v2", 1))
      _ <- e.clock.advance(Duration.ofMinutes(1))
      t2 <- e.clock.now
      _ <- e.comments.editComment(ann.id, op, edit("v3", 2))
      _ <- e.clock.advance(Duration.ofMinutes(1))
      t3 <- e.clock.now
      last <- e.comments.editComment(ann.id, op, edit("v4", 3))
      h <- history(e, op)
      cur <- current(e, op)
      inv <- e.invariants
    } yield {
      assertEquals(h, List((1, "opening", t0), (2, "v2", t1), (3, "v3", t2)))
      assertEquals(cur, ("v4", 4, Some(t3)))
      assertEquals(edited(last).revision.map(_.value), Some(4))
      assertEquals(inv, Nil)
    }
  }

  dbTest("Unchanged: the exact same body writes nothing, whatever expected_revision says") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      _ <- e.comments.editComment(ann.id, op, edit("second", 1))
      before <- current(e, op)
      _ <- e.clock.advance(Duration.ofHours(1))
      same <- e.comments.editComment(ann.id, op, edit("second", 2))
      stale <- e.comments.editComment(ann.id, op, edit("second", 1)) // a retried edit
      future <- e.comments.editComment(ann.id, op, edit("second", 99))
      after <- current(e, op)
      h <- history(e, op)
      inv <- e.invariants
    } yield {
      List(same, stale, future).foreach {
        case EditCommentResult.Unchanged(v) =>
          assertEquals(v.revision.map(_.value), Some(2))
          assertEquals(v.body.map(_.value), Some("second"))
        case other => fail(s"expected Unchanged, got $other")
      }
      assertEquals(after, before)
      assertEquals(h.map(_._1), List(1))
      assertEquals(inv, Nil)
    }
  }

  dbTest("Unchanged on an unedited comment keeps revision 1 and no edited_at") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      res <- e.comments.editComment(ann.id, op, edit("opening", 1))
      cur <- current(e, op)
      n <- e.n("SELECT count(*) FROM comment_revision")
    } yield {
      res match {
        case EditCommentResult.Unchanged(v) => assertEquals((v.revision.map(_.value), v.editedAt), (Some(1), None))
        case other                          => fail(s"$other")
      }
      assertEquals(cur._2, 1)
      assertEquals(cur._3, None)
      assertEquals(n, 0L)
    }
  }

  dbTest("a body differing only in whitespace or case is an edit, not Unchanged") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      a <- e.comments.editComment(ann.id, op, edit("opening ", 1))
      b <- e.comments.editComment(ann.id, op, edit("Opening ", 2))
    } yield {
      assertEquals(edited(a).revision.map(_.value), Some(2))
      assertEquals(edited(b).revision.map(_.value), Some(3))
    }
  }

  dbTest("Stale: an old revision and a future revision, nothing written") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      _ <- e.comments.editComment(ann.id, op, edit("v2", 1))
      before <- current(e, op)
      old <- e.comments.editComment(ann.id, op, edit("other", 1))
      future <- e.comments.editComment(ann.id, op, edit("other", 3))
      huge <- e.comments.editComment(ann.id, op, edit("other", Int.MaxValue))
      after <- current(e, op)
      h <- history(e, op)
      inv <- e.invariants
    } yield {
      assertEquals(List(old, future, huge), List.fill(3)(EditCommentResult.Stale))
      assertEquals(after, before)
      assertEquals(h.size, 1)
      assertEquals(inv, Nil)
    }
  }

  dbTest("outcomes in order: NotSignedIn, NotFound, NotAuthor, Gone before Unchanged and Stale") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th, op) = st
      nobody <- e.comments.editComment(UserId(999999L), op, edit("x", 1))
      missing <- e.comments.editComment(ann.id, CommentId(UUID.randomUUID()), edit("x", 1))
      notAuthor <- e.comments.editComment(bob.id, op, edit("x", 1))
      notAuthorSame <- e.comments.editComment(bob.id, op, edit("opening", 1)) // same body, still not the author
      // Gone: deleted, whatever the body or revision
      r1 = reqOf("to delete")
      _ <- e.comments.reply(bob.id, th, r1)
      _ <- e.comments.deleteComment(bob.id, r1.id)
      deleted <- e.comments.editComment(bob.id, r1.id, edit("x", 1))
      deletedStale <- e.comments.editComment(bob.id, r1.id, edit("x", 7))
      // Gone: hidden
      r2 = reqOf("to hide")
      _ <- e.comments.reply(bob.id, th, r2)
      _ <- e.setStatus(r2.id, "hidden")
      hidden <- e.comments.editComment(bob.id, r2.id, edit("x", 1))
      hiddenSame <- e.comments.editComment(bob.id, r2.id, edit("to hide", 1))
      // not the author of a removed comment: NotAuthor, not Gone
      notAuthorGone <- e.comments.editComment(ann.id, r1.id, edit("x", 1))
      notAuthorHidden <- e.comments.editComment(ann.id, r2.id, edit("x", 1))
      inv <- e.invariants
    } yield {
      assertEquals(nobody, EditCommentResult.NotSignedIn)
      assertEquals(missing, EditCommentResult.NotFound)
      assertEquals(notAuthor, EditCommentResult.NotAuthor)
      assertEquals(notAuthorSame, EditCommentResult.NotAuthor)
      assertEquals(List(deleted, deletedStale, hidden, hiddenSame), List.fill(4)(EditCommentResult.Gone))
      assertEquals(notAuthorGone, EditCommentResult.NotAuthor)
      assertEquals(notAuthorHidden, EditCommentResult.NotAuthor)
      assertEquals(inv, Nil)
    }
  }

  dbTest("NotSignedIn for a deleted account; its comments cannot be edited by others") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, th, _) = st
      c <- e.user("carl@example.org", "Carl")
      r = reqOf("carl says")
      _ <- e.comments.reply(c._1.id, th, r)
      _ <- e.accounts.deleteAccount(AuthenticatedUser(c._1, c._2.hash), Pw)
      byDeleted <- e.comments.editComment(c._1.id, r.id, edit("changed", 1))
      byOther <- e.comments.editComment(ann.id, r.id, edit("changed", 1))
      inv <- e.invariants
    } yield {
      assertEquals(byDeleted, EditCommentResult.NotSignedIn)
      assertEquals(byOther, EditCommentResult.NotAuthor)
      assertEquals(inv, Nil)
    }
  }

  dbTest("Gone when the opening comment was the thread's last and is deleted; whole thread removed") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      _ <- e.comments.deleteComment(ann.id, op)
      res <- e.comments.editComment(ann.id, op, edit("late fix", 1))
      inv <- e.invariants
    } yield {
      assertEquals(res, EditCommentResult.Gone)
      assertEquals(inv, Nil)
    }
  }

  dbTest("Gone when the comment's thread was hidden by moderation") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      _ <- e.setStatus(op, "hidden")
      res <- e.comments.editComment(ann.id, op, edit("late fix", 1))
      inv <- e.invariants
    } yield {
      assertEquals(res, EditCommentResult.Gone)
      assertEquals(inv, Nil)
    }
  }

  dbTest("editing the opening comment updates preview and preview author; reply edits do not") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th, op) = st
      r = reqOf("bob reply")
      _ <- e.comments.reply(bob.id, th, r)
      before <- threadRow(e, th)
      _ <- e.clock.advance(Duration.ofMinutes(5))
      _ <- e.comments.editComment(bob.id, r.id, edit("bob reply, edited", 1))
      afterReply <- threadRow(e, th)
      _ <- e.comments.editComment(ann.id, op, edit("  **new**   opening ", 1))
      afterOpening <- threadRow(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(afterReply, before)
      assertEquals(afterOpening._3, Some(Preview.of(CommentBody.from("  **new**   opening ").toOption.get)))
      assertEquals(afterOpening._4, Some(ann.id.value))
      assertEquals(afterOpening._1, "visible")
      assertEquals(inv, Nil)
    }
  }

  dbTest("after the opening comment is deleted, editing the new first visible comment changes the preview") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th, op) = st
      r = reqOf("second")
      _ <- e.comments.reply(bob.id, th, r)
      _ <- e.comments.deleteComment(ann.id, op)
      before <- threadRow(e, th)
      _ <- e.comments.editComment(bob.id, r.id, edit("second, edited", 1))
      after <- threadRow(e, th)
      inv <- e.invariants
    } yield {
      assertEquals(before._3, Some("second"))
      assertEquals(after._3, Some("second, edited"))
      assertEquals(after._4, Some(bob.id.value))
      assertEquals(inv, Nil)
    }
  }

  dbTest("an edit moves neither last_activity_at nor comment_count") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th, op) = st
      _ <- e.comments.reply(bob.id, th, reqOf("reply"))
      before <- threadRow(e, th)
      _ <- e.clock.advance(Duration.ofHours(3))
      _ <- e.comments.editComment(ann.id, op, edit("edited", 1))
      after <- threadRow(e, th)
    } yield {
      assertEquals(after._2, before._2)
      assertEquals(after._5, before._5)
    }
  }

  dbTest("edited_at stays monotonic when the clock runs behind the last edit") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, _, op) = st
      _ <- e.clock.advance(Duration.ofHours(1))
      _ <- e.comments.editComment(ann.id, op, edit("v2", 1))
      first <- current(e, op)
      _ <- e.clock.advance(Duration.ofMinutes(-30))
      _ <- e.comments.editComment(ann.id, op, edit("v3", 2))
      second <- current(e, op)
      h <- history(e, op)
      inv <- e.invariants
    } yield {
      assertEquals(second._2, 3)
      assert(!second._3.get.isBefore(first._3.get), s"$first -> $second")
      assertEquals(h.map(_._1), List(1, 2))
      assertEquals(inv, Nil)
    }
  }

  dbTest("edits are not rate limited: they do not consume the 20-an-hour quota and work at the limit") { xa =>
    for {
      st <- setup(xa) // Ann has created 1 comment
      (e, ann, _, th, op) = st
      // 18 more replies in the same instant bring Ann to 19; then edit repeatedly.
      _ <- List.fill(18)(()).traverse(_ => e.comments.reply(ann.id, th, reqOf("filler")))
      _ <- List.tabulate(6)(i => e.comments.editComment(ann.id, op, edit(s"edit $i", i + 1))).sequence
      twentieth <- e.comments.reply(ann.id, th, reqOf("twentieth"))
      // now at the limit: the 21st is limited, but edits still work
      limited <- e.comments.reply(ann.id, th, reqOf("twenty-first"))
      more <- e.comments.editComment(ann.id, op, edit("still works", 7))
      inv <- e.invariants
    } yield {
      assert(twentieth.isInstanceOf[ReplyResult.Created], twentieth.toString)
      assert(limited.isInstanceOf[ReplyResult.RateLimited], limited.toString)
      assertEquals(edited(more).revision.map(_.value), Some(8))
      assertEquals(inv, Nil)
    }
  }

  // replay -------------------------------------------------------------------------------------------------

  dbTest("createThread replay after an edit: the original request is Replayed, the edited text is Conflict") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      original = newThread(body = "original text")
      _ <- e.comments.createThread(a._1.id, original)
      op <- openingId(e, original.id)
      _ <- e.comments.editComment(a._1.id, op, edit("edited text", 1))
      _ <- e.comments.editComment(a._1.id, op, edit("edited again", 2))
      replayOriginal <- e.comments.createThread(a._1.id, original)
      sendEdited <- e.comments.createThread(a._1.id, newThread(id = original.id.value, body = "edited text"))
      sendLatest <- e.comments.createThread(a._1.id, newThread(id = original.id.value, body = "edited again"))
      threads <- e.n("SELECT count(*) FROM thread")
      inv <- e.invariants
    } yield {
      replayOriginal match {
        case CreateThreadResult.Replayed(d) =>
          assertEquals(d.comments.head.body.map(_.value), Some("edited again"))
          assertEquals(d.comments.head.revision.map(_.value), Some(3))
        case other => fail(s"expected Replayed, got $other")
      }
      assertEquals(sendEdited, CreateThreadResult.Conflict)
      assertEquals(sendLatest, CreateThreadResult.Conflict)
      assertEquals(threads, 1L)
      assertEquals(inv, Nil)
    }
  }

  dbTest("reply replay after an edit: the original request is Replayed, the edited text is Conflict") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th, _) = st
      r = reqOf("first words")
      _ <- e.comments.reply(bob.id, th, r)
      _ <- e.comments.editComment(bob.id, r.id, edit("second words", 1))
      _ <- e.comments.editComment(bob.id, r.id, edit("third words", 2))
      replay <- e.comments.reply(bob.id, th, r)
      sendEdited <- e.comments.reply(bob.id, th, reqOf("second words", r.id.value))
      sendLatest <- e.comments.reply(bob.id, th, reqOf("third words", r.id.value))
      n <- e.n("SELECT count(*) FROM comment")
      inv <- e.invariants
    } yield {
      replay match {
        case ReplyResult.Replayed(v) => assertEquals(v.body.map(_.value), Some("third words"))
        case other                   => fail(s"expected Replayed, got $other")
      }
      assertEquals(sendEdited, ReplyResult.Conflict)
      assertEquals(sendLatest, ReplyResult.Conflict)
      assertEquals(n, 2L)
      assertEquals(inv, Nil)
    }
  }

  dbTest("replay of a thread whose opening comment was edited then the thread hidden is still Gone") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      original = newThread(body = "original text")
      _ <- e.comments.createThread(a._1.id, original)
      op <- openingId(e, original.id)
      _ <- e.comments.editComment(a._1.id, op, edit("edited text", 1))
      _ <- e.setStatus(op, "hidden")
      res <- e.comments.createThread(a._1.id, original)
    } yield assertEquals(res, CreateThreadResult.Gone)
  }

  // reading --------------------------------------------------------------------------------------------------

  dbTest("ThreadLoader: revision on visible comments, editedAt only once edited, placeholders get neither") { xa =>
    for {
      st <- setup(xa)
      (e, ann, bob, th, op) = st
      plain = reqOf("never edited")
      gone = reqOf("will be deleted")
      hid = reqOf("will be hidden")
      _ <- List(hid, gone, plain).traverse(r => e.comments.reply(bob.id, th, r))
      _ <- e.comments.editComment(ann.id, op, edit("opening v2", 1))
      _ <- e.clock.advance(Duration.ofMinutes(1))
      _ <- e.comments.editComment(bob.id, gone.id, edit("edited then deleted", 1))
      _ <- e.comments.editComment(bob.id, hid.id, edit("edited then hidden", 1))
      _ <- e.comments.deleteComment(bob.id, gone.id)
      _ <- e.setStatus(hid.id, "hidden")
      shown <- e.repo.thread(th, Some(ann.id))
      anon <- e.repo.thread(th, None)
    } yield {
      val cs = shown match {
        case ThreadLookup.Found(t) => t.comments
        case other                 => fail(s"$other")
      }
      // a trailing hidden comment shows no placeholder, so the hidden one is not last
      val (opening, h, g, p) = (cs(0), cs(1), cs(2), cs(3))
      assertEquals(opening.revision.map(_.value), Some(2))
      assert(opening.editedAt.isDefined)
      assertEquals((p.revision.map(_.value), p.editedAt), (Some(1), None))
      assertEquals((g.status, g.revision, g.editedAt), (CommentStatus.Deleted, None, None))
      assertEquals((h.status, h.revision, h.editedAt), (CommentStatus.Hidden, None, None))
      anon match {
        case ThreadLookup.Found(t) =>
          assertEquals(
            t.comments.map(c => (c.revision.map(_.value), c.editedAt.isDefined)),
            List((Some(2), true), (None, false), (None, false), (Some(1), false))
          )
          assert(t.comments.forall(!_.mine))
        case other => fail(s"$other")
      }
    }
  }

  dbTest("createThread and reply views carry revision 1 and no editedAt") { xa =>
    for {
      st <- setup(xa)
      (e, _, bob, th, _) = st
      r <- e.comments.reply(bob.id, th, reqOf("hello"))
      shown <- e.repo.thread(th, None)
    } yield {
      r match {
        case ReplyResult.Created(v) => assertEquals((v.revision.map(_.value), v.editedAt), (Some(1), None))
        case other                  => fail(s"$other")
      }
      shown match {
        case ThreadLookup.Found(t) =>
          assert(t.comments.forall(c => c.revision.contains(Revision.First) && c.editedAt.isEmpty))
        case other => fail(s"$other")
      }
    }
  }
}
