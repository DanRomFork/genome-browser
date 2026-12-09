package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.Pw
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.util.UUID
import scala.concurrent.duration.*

/** B4.8: deleting an account keeps its comments and renders them as "deleted user". */
class AccountDeletionSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def au(u: User, s: SecretToken) = AuthenticatedUser(u, s.hash)
  private def acc(s: String) = Accession.from(s).fold(e => sys.error(e.message), identity)
  private def sn(s: String) = SequenceName.from(s).fold(e => sys.error(e.message), identity)

  private def found(r: ThreadLookup): ThreadDetail = r match {
    case ThreadLookup.Found(d) => d
    case other                 => fail(s"expected Found, got $other")
  }

  private def summaries(e: Env): IO[List[ThreadSummary]] =
    e.repo.markers(acc(Asm), sn(Seq1), 0, 5000).map {
      case MarkersResult.Threads(ts) => ts
      case other                     => fail(s"expected Threads, got $other")
    }

  private def reply(text: String) = NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).toOption.get)

  private def openingId(e: Env, th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(e.xa)
      .map(CommentId(_))

  private def status(e: Env, id: CommentId): IO[String] =
    sql"SELECT status FROM comment WHERE id = ${id.value}".query[String].unique.transact(e.xa)

  dbTest("after deleteAccount: comments stay, show DeletedUser, mine is false for every viewer incl. a reused email") {
    xa =>
      for {
        e <- env(xa)
        dora <- e.user("dora@example.org", "Dora Zed")
        bob <- e.user("bob@example.org", "Bob")
        t1 = newThread(start = 100, end = 200, body = "dora opens")
        t2 = newThread(start = 300, end = 400, body = "dora second")
        _ <- e.comments.createThread(dora._1.id, t1)
        _ <- e.comments.createThread(dora._1.id, t2)
        bobReply = reply("bob replies")
        doraReply = reply("dora replies")
        _ <- e.comments.reply(bob._1.id, t1.id, bobReply)
        _ <- e.comments.reply(dora._1.id, t1.id, doraReply)
        before <- e.repo.thread(t1.id, Some(dora._1.id)).map(found)
        del <- e.accounts.deleteAccount(au(dora._1, dora._2), Pw)
        fresh <- e.user("dora@example.org", "Dora Zed") // the email is free again
        anon <- e.repo.thread(t1.id, None).map(found)
        asBob <- e.repo.thread(t1.id, Some(bob._1.id)).map(found)
        asFresh <- e.repo.thread(t1.id, Some(fresh._1.id)).map(found)
        asOldId <- e.repo.thread(t1.id, Some(dora._1.id)).map(found) // a stale viewer id owns nothing
        t2View <- e.repo.thread(t2.id, Some(fresh._1.id)).map(found)
        inv <- e.invariants
      } yield {
        assertEquals(del, DeleteAccountResult.Deleted)
        assertNotEquals(fresh._1.id, dora._1.id)
        assertEquals(before.comments.map(_.mine), List(true, false, true))
        val deleted = Author.DeletedUser
        for (d <- List(anon, asBob, asFresh)) {
          assertEquals(d.commentCount, 3)
          assertEquals(d.comments.map(_.status), List.fill(3)(CommentStatus.Visible))
          assertEquals(d.comments.flatMap(_.author), List(deleted, Author.Named(bob._1.displayName), deleted))
          assertEquals(
            d.comments.flatMap(_.body.map(_.value)),
            List("dora opens", "bob replies", "dora replies")
          )
        }
        assertEquals(anon.comments.map(_.mine), List(false, false, false))
        assertEquals(asBob.comments.map(_.mine), List(false, true, false))
        assertEquals(asFresh.comments.map(_.mine), List(false, false, false))
        assertEquals(asOldId.comments.map(_.mine), List(false, false, false))
        assertEquals(t2View.comments.flatMap(_.author), List(deleted))
        assertEquals(t2View.comments.map(_.mine), List(false))
        assertEquals(inv, Nil)
      }
  }

  dbTest("markers keep the threads and show the deleted user as preview author") { xa =>
    for {
      e <- env(xa)
      dora <- e.user("dora@example.org", "Dora Zed")
      bob <- e.user("bob@example.org", "Bob")
      t1 = newThread(start = 100, end = 200, body = "dora opens")
      t2 = newThread(start = 300, end = 400, body = "bob opens")
      _ <- e.comments.createThread(dora._1.id, t1)
      _ <- e.comments.createThread(bob._1.id, t2)
      _ <- e.comments.reply(bob._1.id, t1.id, reply("bob replies"))
      _ <- e.accounts.deleteAccount(au(dora._1, dora._2), Pw)
      ts <- summaries(e)
    } yield {
      assertEquals(ts.map(_.id), List(t1.id, t2.id))
      assertEquals(ts.map(_.author), List(Author.DeletedUser, Author.Named(bob._1.displayName)))
      assertEquals(ts.map(_.preview), List("dora opens", "bob opens"))
      assertEquals(ts.map(_.commentCount), List(2, 1))
    }
  }

  dbTest("nobody can delete the deleted user's comments; the old session is NotSignedIn, others NotAuthor") { xa =>
    for {
      e <- env(xa)
      dora <- e.user("dora@example.org", "Dora Zed")
      bob <- e.user("bob@example.org", "Bob")
      t1 = newThread(body = "dora opens")
      _ <- e.comments.createThread(dora._1.id, t1)
      opening <- openingId(e, t1.id)
      _ <- e.accounts.deleteAccount(au(dora._1, dora._2), Pw)
      fresh <- e.user("dora@example.org", "Dora Zed")
      byOld <- e.comments.deleteComment(dora._1.id, opening)
      byBob <- e.comments.deleteComment(bob._1.id, opening)
      byFresh <- e.comments.deleteComment(fresh._1.id, opening)
      st <- status(e, opening)
      d <- e.repo.thread(t1.id, None).map(found)
      // the old identity cannot write either
      newReply <- e.comments.reply(dora._1.id, t1.id, reply("ghost"))
      newThreadAttempt <- e.comments.createThread(dora._1.id, newThread())
      inv <- e.invariants
    } yield {
      assertEquals(byOld, DeleteCommentResult.NotSignedIn)
      assertEquals(byBob, DeleteCommentResult.NotAuthor)
      assertEquals(byFresh, DeleteCommentResult.NotAuthor)
      assertEquals(st, "visible")
      assertEquals(d.commentCount, 1)
      assertEquals(newReply, ReplyResult.NotSignedIn)
      assertEquals(newThreadAttempt, CreateThreadResult.NotSignedIn)
      assertEquals(inv, Nil)
    }
  }

  dbTest("comment hide still works on a deleted user's comments") { xa =>
    for {
      e <- env(xa)
      dora <- e.user("dora@example.org", "Dora Zed")
      bob <- e.user("bob@example.org", "Bob")
      t1 = newThread(start = 100, end = 200, body = "dora opens")
      t2 = newThread(start = 300, end = 400, body = "dora alone")
      _ <- e.comments.createThread(dora._1.id, t1)
      _ <- e.comments.createThread(dora._1.id, t2)
      doraReply = reply("dora replies")
      _ <- e.comments.reply(dora._1.id, t1.id, doraReply)
      _ <- e.comments.reply(bob._1.id, t1.id, reply("bob replies"))
      op1 <- openingId(e, t1.id)
      op2 <- openingId(e, t2.id)
      _ <- e.accounts.deleteAccount(au(dora._1, dora._2), Pw)
      admin = CommentAdmin.database[IO](xa, e.clock.now)
      h1 <- admin.hide(doraReply.id)
      again <- admin.hide(doraReply.id)
      h2 <- admin.hide(op2) // the only visible comment: the thread goes hidden
      d1 <- e.repo.thread(t1.id, None).map(found)
      g2 <- e.repo.thread(t2.id, None)
      ts <- summaries(e)
      inv <- e.invariants
    } yield {
      assertEquals(h1, HideCommentResult.Hidden(ThreadStatus.Visible))
      assertEquals(again, HideCommentResult.AlreadyHidden(ThreadStatus.Visible))
      assertEquals(h2, HideCommentResult.Hidden(ThreadStatus.Hidden))
      assertEquals(d1.comments.map(_.status), List(CommentStatus.Visible, CommentStatus.Hidden, CommentStatus.Visible))
      assertEquals(d1.comments.flatMap(_.author), List(Author.DeletedUser, Author.Named(bob._1.displayName)))
      assertEquals(g2, ThreadLookup.Gone)
      assertEquals(ts.map(_.id), List(t1.id))
      assertNotEquals(op1, op2)
      assertEquals(inv, Nil)
    }
  }

  dbTest(
    "generic personal-data scan passes with threads, replies, edits with history, a hidden and a deleted comment and feature labels"
  ) { xa =>
    val email = "scan.target@example.org"
    val name = "Scanname Zyx"
    for {
      e <- env(xa)
      u <- e.user(email, name)
      bob <- e.user("bob@example.org", "Bob")
      // Bodies and labels are the user's published text and are kept, so they must not contain the personal data.
      t1 = newThread(start = FeatureStart, end = FeatureEnd, body = "does this exon exist", feature = Some(Feature))
      t2 = newThread(start = 300, end = 400, body = "second thread")
      t3 = newThread(start = 500, end = 600, body = "third thread, soon removed")
      _ <- e.comments.createThread(u._1.id, t1)
      _ <- e.comments.createThread(u._1.id, t2)
      _ <- e.comments.createThread(u._1.id, t3)
      r1 = reply("my own reply")
      hid = reply("will be hidden")
      gone = reply("will be deleted")
      _ <- e.comments.reply(u._1.id, t1.id, r1)
      _ <- e.comments.reply(u._1.id, t1.id, hid)
      _ <- e.comments.reply(u._1.id, t1.id, gone)
      _ <- e.comments.reply(bob._1.id, t2.id, reply("bob answers"))
      // two edits of one comment put rows into comment_revision
      _ <- e.comments.editComment(u._1.id, r1.id, CommentEdit.from("my own reply, edited", 1).toOption.get)
      _ <- e.comments.editComment(u._1.id, r1.id, CommentEdit.from("my own reply, edited again", 2).toOption.get)
      revRows <- e.n("SELECT count(*) FROM comment_revision")
      _ <- CommentAdmin.database[IO](xa, e.clock.now).hide(hid.id)
      _ <- e.comments.deleteComment(u._1.id, gone.id)
      op3 <- openingId(e, t3.id)
      _ <- e.comments.deleteComment(u._1.id, op3)
      del <- e.accounts.deleteAccount(au(u._1, u._2), Pw)
      cols <- sql"""SELECT table_name, column_name FROM information_schema.columns
                      WHERE table_schema = 'public' AND data_type IN ('text', 'character varying')"""
        .query[(String, String)]
        .to[List]
        .transact(xa)
      hits <- cols.traverse { case (t, c) =>
        Fragment
          .const(s"""SELECT count(*) FROM "$t" WHERE "$c" ILIKE '%scan.target%' OR "$c" ILIKE '%Scanname%'""")
          .query[Long]
          .unique
          .transact(xa)
          .map(k => (t, c, k))
      }
      rows <- e.n("SELECT count(*) FROM comment")
      d1 <- e.repo.thread(t1.id, None).map(found)
      history <- e.repo.revisions(r1.id)
      inv <- e.invariants
    } yield {
      assertEquals(del, DeleteAccountResult.Deleted)
      val tables = cols.map(_._1).toSet
      assert(Set("app_user", "comment", "thread", "comment_revision").subsetOf(tables), tables.toString)
      assertEquals(revRows, 2L)
      history match {
        case RevisionsLookup.Found(versions) =>
          assertEquals(
            versions.map(v => (v.revision.value, v.body.value)),
            List((1, "my own reply"), (2, "my own reply, edited"), (3, "my own reply, edited again"))
          )
        case other => fail(s"expected Found, got $other")
      }
      assertEquals(hits.filter(_._3 > 0), Nil)
      assertEquals(rows, 7L) // nothing was removed with the account
      assertEquals(d1.comments.flatMap(_.author).distinct, List(Author.DeletedUser))
      assertEquals(inv, Nil)
    }
  }
}
