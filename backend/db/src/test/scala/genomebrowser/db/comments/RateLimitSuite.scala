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

import java.time.Duration
import java.util.UUID
import scala.concurrent.duration.*

/** The 20-new-comments-per-rolling-hour limit (B4.6), at service level. */
class RateLimitSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private def reqOf(text: String = "a reply", id: UUID = UUID.randomUUID()): NewReply =
    NewReply(CommentId(id), CommentBody.from(text).fold(e => fail(e.message), identity))

  private def comments(e: Env): IO[Long] = e.n("SELECT count(*) FROM comment")
  private def threads(e: Env): IO[Long] = e.n("SELECT count(*) FROM thread")

  /** Creates `n` threads, one per second, leaving the clock one second after the last. Returns the requests. */
  private def threadsOneSecondApart(e: Env, u: UserId, n: Int): IO[List[NewThread]] =
    List.fill(n)(()).traverse { _ =>
      val req = newThread()
      e.comments.createThread(u, req).flatTap(r => IO(assert(r.isInstanceOf[CreateThreadResult.Created], r))) *>
        e.clock.advance(Duration.ofSeconds(1)).as(req)
    }

  /** One thread then `n - 1` replies, one per second. Returns the thread, its request and the replies. */
  private def mixed(e: Env, u: UserId, n: Int): IO[(NewThread, List[NewReply])] = {
    val th = newThread()
    for {
      _ <- e.comments.createThread(u, th)
      _ <- e.clock.advance(Duration.ofSeconds(1))
      rs <- List.fill(n - 1)(()).traverse { _ =>
        val r = reqOf()
        e.comments.reply(u, th.id, r).flatTap(x => IO(assert(x.isInstanceOf[ReplyResult.Created], x))) *>
          e.clock.advance(Duration.ofSeconds(1)).as(r)
      }
    } yield (th, rs)
  }

  dbTest("20 mixed threads and replies succeed; the 21st thread and the 21st reply are RateLimited, nothing written") {
    xa =>
      for {
        e <- env(xa)
        a <- e.user("ann@example.org")
        _ <- threadsOneSecondApart(e, a._1.id, 10)
        th = newThread()
        _ <- e.comments.createThread(a._1.id, th) // 11th
        _ <- e.clock.advance(Duration.ofSeconds(1))
        rs <- List.fill(9)(()).traverse { _ =>
          e.comments.reply(a._1.id, th.id, reqOf()) <* e.clock.advance(Duration.ofSeconds(1))
        }
        _ <- IO(assert(rs.forall(_.isInstanceOf[ReplyResult.Created]), rs.toString))
        _ <- e.clock.advance(Duration.ofMillis(500)) // now = t0 + 20.5 s; oldest = t0
        before <- (threads(e), comments(e)).tupled
        t21 <- e.comments.createThread(a._1.id, newThread())
        r21 <- e.comments.reply(a._1.id, th.id, reqOf())
        after <- (threads(e), comments(e)).tupled
        inv <- e.invariants
      } yield {
        assertEquals(before, (11L, 20L))
        assertEquals(t21, CreateThreadResult.RateLimited(3580)) // 3600 - 20.5 = 3579.5, rounded up
        assertEquals(r21, ReplyResult.RateLimited(3580))
        assertEquals(after, before)
        assertEquals(inv, Nil)
      }
  }

  dbTest("threads and replies count together: 1 thread + 19 replies blocks a thread; 20 threads block a reply") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      b <- e.user("bob@example.org", "Bob")
      _ <- mixed(e, a._1.id, 20)
      t <- e.comments.createThread(a._1.id, newThread())
      ths <- threadsOneSecondApart(e, b._1.id, 20)
      r <- e.comments.reply(b._1.id, ths.head.id, reqOf())
    } yield {
      assert(t.isInstanceOf[CreateThreadResult.RateLimited], t.toString)
      assert(r.isInstanceOf[ReplyResult.RateLimited], r.toString)
    }
  }

  dbTest("retry-after is oldest + 1h - now, at least 1 second, rounded up") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      _ <- threadsOneSecondApart(e, a._1.id, 20) // t0 .. t0+19, clock at t0+20
      exact <- e.comments.createThread(a._1.id, newThread()) // 3600 - 20 = 3580 exactly
      _ <- e.clock.set(t0.plusSeconds(3599).plusMillis(800)) // 0.2 s before the oldest leaves
      almost <- e.comments.createThread(a._1.id, newThread())
    } yield {
      assertEquals(exact, CreateThreadResult.RateLimited(3580))
      assertEquals(almost, CreateThreadResult.RateLimited(1))
    }
  }

  dbTest("the window slides: allowed again exactly when the oldest leaves, and limited again after one") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      _ <- threadsOneSecondApart(e, a._1.id, 20)
      _ <- e.clock.set(t0.plusSeconds(3599))
      blocked <- e.comments.createThread(a._1.id, newThread())
      _ <- e.clock.set(t0.plusSeconds(3600)) // oldest (t0) is exactly one hour old: no longer counted
      allowed <- e.comments.createThread(a._1.id, newThread())
      again <- e.comments.createThread(a._1.id, newThread()) // window: t0+1 .. t0+19, plus the new one = 20
      _ <- e.clock.set(t0.plusSeconds(7200)) // everything has left
      fresh <- e.comments.createThread(a._1.id, newThread())
    } yield {
      assertEquals(blocked, CreateThreadResult.RateLimited(1))
      assert(allowed.isInstanceOf[CreateThreadResult.Created], allowed.toString)
      assertEquals(again, CreateThreadResult.RateLimited(1)) // oldest now t0+1 -> 3601 - 3600
      assert(fresh.isInstanceOf[CreateThreadResult.Created], fresh.toString)
    }
  }

  dbTest("deleted and hidden comments still count; deleting does not refund the limit") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      b <- e.user("bob@example.org", "Bob")
      thr <- mixed(e, a._1.id, 20)
      (th, rs) = thr
      d1 <- e.comments.deleteComment(a._1.id, rs.head.id)
      d2 <- e.comments.deleteComment(a._1.id, rs(1).id)
      _ <- e.setStatus(rs(2).id, "hidden")
      r <- e.comments.reply(a._1.id, th.id, reqOf())
      t <- e.comments.createThread(a._1.id, newThread())
      // still visible to Bob, whose own quota is untouched
      rb <- e.comments.reply(b._1.id, th.id, reqOf())
    } yield {
      assertEquals((d1, d2), (DeleteCommentResult.Deleted, DeleteCommentResult.Deleted))
      assert(r.isInstanceOf[ReplyResult.RateLimited], r.toString)
      assert(t.isInstanceOf[CreateThreadResult.RateLimited], t.toString)
      assert(rb.isInstanceOf[ReplyResult.Created], rb.toString)
    }
  }

  dbTest("a deleted opening comment (thread gone) still counts toward the author's limit") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      ths <- threadsOneSecondApart(e, a._1.id, 20)
      opening <- sql"SELECT id FROM comment WHERE thread_id = ${ths.head.id.value}".query[UUID].unique.transact(xa)
      _ <- e.comments.deleteComment(a._1.id, CommentId(opening))
      t <- e.comments.createThread(a._1.id, newThread())
    } yield assert(t.isInstanceOf[CreateThreadResult.RateLimited], t.toString)
  }

  dbTest("other users are unaffected by someone else's limit") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      b <- e.user("bob@example.org", "Bob")
      thr <- mixed(e, a._1.id, 20)
      (th, _) = thr
      ta <- e.comments.createThread(a._1.id, newThread())
      tb <- e.comments.createThread(b._1.id, newThread())
      rb <- e.comments.reply(b._1.id, th.id, reqOf())
    } yield {
      assert(ta.isInstanceOf[CreateThreadResult.RateLimited], ta.toString)
      assert(tb.isInstanceOf[CreateThreadResult.Created], tb.toString)
      assert(rb.isInstanceOf[ReplyResult.Created], rb.toString)
    }
  }

  dbTest("replays are neither counted nor blocked at the limit (thread and reply)") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      thr <- mixed(e, a._1.id, 20)
      (th, rs) = thr
      n0 <- comments(e)
      rt <- e.comments.createThread(a._1.id, th)
      rr <- e.comments.reply(a._1.id, th.id, rs.last)
      // a replay never counted as new: repeating it many times changes nothing
      more <- List.fill(5)(e.comments.reply(a._1.id, th.id, rs.head)).sequence
      n1 <- comments(e)
      blocked <- e.comments.reply(a._1.id, th.id, reqOf())
    } yield {
      assert(rt.isInstanceOf[CreateThreadResult.Replayed], rt.toString)
      assert(rr.isInstanceOf[ReplyResult.Replayed], rr.toString)
      assert(more.forall(_.isInstanceOf[ReplyResult.Replayed]), more.toString)
      assertEquals((n0, n1), (20L, 20L))
      assert(blocked.isInstanceOf[ReplyResult.RateLimited], blocked.toString)
    }
  }

  dbTest("Invalid, Conflict, Gone and not-found answer at the limit and consume no quota") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      b <- e.user("bob@example.org", "Bob")
      // a hidden thread and a thread with a deleted comment first, then fill up to 19
      hidden = newThread()
      _ <- e.comments.createThread(a._1.id, hidden)
      hiddenOpening <- sql"SELECT id FROM comment WHERE thread_id = ${hidden.id.value}"
        .query[UUID]
        .unique
        .transact(xa)
      _ <- e.setStatus(CommentId(hiddenOpening), "hidden")
      thr <- mixed(e, a._1.id, 19)
      (th, rs) = thr
      // deleted reply by Ann on the open thread
      delId = rs.last.id
      _ <- e.comments.deleteComment(a._1.id, delId)
      // Ann is at 20 now (hidden thread + 19 mixed): every one of these is answered by its own rule
      invalid <- e.comments.createThread(a._1.id, newThread(sequence = "no-such-seq"))
      conflict <- e.comments.createThread(a._1.id, newThread(id = th.id.value, body = "different"))
      goneThread <- e.comments.createThread(a._1.id, hidden)
      threadGone <- e.comments.reply(a._1.id, hidden.id, reqOf())
      notFound <- e.comments.reply(a._1.id, ThreadId(UUID.randomUUID()), reqOf())
      replyConflict <- e.comments.reply(a._1.id, th.id, rs.head.copy(body = CommentBody.from("other").toOption.get))
      otherUserSameId <- e.comments.reply(b._1.id, th.id, rs.head)
      commentGone <- e.comments.reply(a._1.id, th.id, rs.last)
      n <- comments(e)
      blocked <- e.comments.reply(a._1.id, th.id, reqOf())
    } yield {
      assert(invalid.isInstanceOf[CreateThreadResult.Invalid], invalid.toString)
      assertEquals(conflict, CreateThreadResult.Conflict)
      assertEquals(goneThread, CreateThreadResult.Gone)
      assertEquals(threadGone, ReplyResult.ThreadGone)
      assertEquals(notFound, ReplyResult.ThreadNotFound)
      assertEquals(replyConflict, ReplyResult.Conflict)
      assertEquals(otherUserSameId, ReplyResult.Conflict)
      assertEquals(commentGone, ReplyResult.CommentGone)
      assertEquals(n, 20L)
      assert(blocked.isInstanceOf[ReplyResult.RateLimited], blocked.toString)
    }
  }

  dbTest("results that are not Created do not use quota: failures at 19 leave room for exactly one more") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      thr <- mixed(e, a._1.id, 19)
      (th, rs) = thr
      _ <- e.comments.createThread(a._1.id, newThread(sequence = "no-such-seq"))
      _ <- e.comments.createThread(a._1.id, newThread(id = th.id.value, start = 5L))
      _ <- e.comments.reply(a._1.id, ThreadId(UUID.randomUUID()), reqOf())
      _ <- e.comments.reply(a._1.id, th.id, rs.head)
      twentieth <- e.comments.reply(a._1.id, th.id, reqOf())
      twentyFirst <- e.comments.reply(a._1.id, th.id, reqOf())
    } yield {
      assert(twentieth.isInstanceOf[ReplyResult.Created], twentieth.toString)
      assert(twentyFirst.isInstanceOf[ReplyResult.RateLimited], twentyFirst.toString)
    }
  }

  dbTest("a deleted user is NotSignedIn rather than RateLimited") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org")
      thr <- mixed(e, a._1.id, 20)
      (th, _) = thr
      _ <- e.accounts.deleteAccount(AuthenticatedUser(a._1, a._2.hash), Pw)
      t <- e.comments.createThread(a._1.id, newThread())
      r <- e.comments.reply(a._1.id, th.id, reqOf())
    } yield {
      assertEquals(t, CreateThreadResult.NotSignedIn)
      assertEquals(r, ReplyResult.NotSignedIn)
    }
  }
}
