package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Duration
import java.util.UUID
import scala.concurrent.duration.*

/** B5.2: CommentRepository.revisions. */
class CommentRevisionsSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private def edit(text: String, expected: Int): CommentEdit =
    CommentEdit.from(text, expected).fold(es => fail(es.toString), identity)

  private def reqOf(text: String): NewReply =
    NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).fold(e => fail(e.message), identity))

  private def openingId(e: Env, th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(e.xa)
      .map(CommentId(_))

  private def found(r: RevisionsLookup): List[CommentRevision] = r match {
    case RevisionsLookup.Found(l) => l
    case other                    => fail(s"expected Found, got $other")
  }

  private def setup(xa: doobie.Transactor[IO]) =
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      req = newThread(body = "opening")
      _ <- e.comments.createThread(a._1.id, req)
      op <- openingId(e, req.id)
    } yield (e, a, req.id, op)

  dbTest("unedited comment: one item, revision 1, current body, created_at = comment created_at") { xa =>
    for {
      st <- setup(xa)
      (e, _, _, op) = st
      created <- e.clock.now
      r <- e.repo.revisions(op)
    } yield {
      val l = found(r)
      assertEquals(l.map(x => (x.revision.value, x.body.value, x.createdAt)), List((1, "opening", created)))
    }
  }

  dbTest("after two edits: three items oldest first, last equals the current body and edited_at") { xa =>
    for {
      st <- setup(xa)
      (e, ann, _, op) = st
      t1 <- e.clock.now
      _ <- e.clock.advance(Duration.ofMinutes(5))
      t2 <- e.clock.now
      _ <- e.comments.editComment(ann._1.id, op, edit("second", 1))
      _ <- e.clock.advance(Duration.ofMinutes(5))
      t3 <- e.clock.now
      _ <- e.comments.editComment(ann._1.id, op, edit("third", 2))
      r <- e.repo.revisions(op)
      cur <- sql"SELECT body, edited_at FROM comment WHERE id = ${op.value}"
        .query[(String, java.time.Instant)]
        .unique
        .transact(xa)
    } yield {
      val l = found(r)
      assertEquals(
        l.map(x => (x.revision.value, x.body.value, x.createdAt)),
        List((1, "opening", t1), (2, "second", t2), (3, "third", t3))
      )
      assertEquals((l.last.body.value, l.last.createdAt), cur)
    }
  }

  dbTest("a reply's history is independent of the opener's") { xa =>
    for {
      st <- setup(xa)
      (e, ann, th, op) = st
      b <- e.user("bob@example.org", "Bob")
      rep = reqOf("bob v1")
      _ <- e.comments.reply(b._1.id, th, rep)
      _ <- e.comments.editComment(b._1.id, rep.id, edit("bob v2", 1))
      rb <- e.repo.revisions(rep.id)
      ro <- e.repo.revisions(op)
    } yield {
      assertEquals(found(rb).map(x => (x.revision.value, x.body.value)), List((1, "bob v1"), (2, "bob v2")))
      assertEquals(found(ro).map(x => (x.revision.value, x.body.value)), List((1, "opening")))
      assert(ann._1.id.value > 0)
    }
  }

  dbTest("deleted, hidden, hidden-then-deleted are Gone; edited-then-deleted too; unknown id NotFound") { xa =>
    for {
      st <- setup(xa)
      (e, ann, th, _) = st
      b <- e.user("bob@example.org", "Bob")
      d = reqOf("d"); h = reqOf("h"); hd = reqOf("hd"); ed = reqOf("ed")
      _ <- List(d, h, hd, ed).foldLeft(IO.unit)((acc, r) => acc *> e.comments.reply(b._1.id, th, r).void)
      _ <- e.comments.deleteComment(b._1.id, d.id)
      _ <- e.setStatus(h.id, "hidden")
      _ <- e.setStatus(hd.id, "hidden")
      _ <- e.setStatus(hd.id, "deleted")
      _ <- e.comments.editComment(b._1.id, ed.id, edit("ed2", 1))
      _ <- e.comments.deleteComment(b._1.id, ed.id)
      rs <- List(d, h, hd, ed).traverse(r => e.repo.revisions(r.id))
      missing <- e.repo.revisions(CommentId(UUID.randomUUID()))
    } yield {
      assertEquals(rs, List.fill(4)(RevisionsLookup.Gone))
      assertEquals(missing, RevisionsLookup.NotFound)
      assert(ann._1.id.value > 0)
    }
  }

  dbTest("author's account deleted: history of a visible comment is still Found with bodies") { xa =>
    for {
      st <- setup(xa)
      (e, _, th, _) = st
      c <- e.user("carl@example.org", "Carl")
      r = reqOf("carl v1")
      _ <- e.comments.reply(c._1.id, th, r)
      _ <- e.comments.editComment(c._1.id, r.id, edit("carl v2", 1))
      _ <- e.accounts.deleteAccount(AuthenticatedUser(c._1, c._2.hash), "correct horse battery")
      res <- e.repo.revisions(r.id)
    } yield assertEquals(found(res).map(x => (x.revision.value, x.body.value)), List((1, "carl v1"), (2, "carl v2")))
  }

  dbTest("thread status is derived: removing every comment removes the thread, each comment is Gone") { xa =>
    for {
      st <- setup(xa)
      (e, ann, th, op) = st
      b <- e.user("bob@example.org", "Bob")
      rep = reqOf("reply")
      _ <- e.comments.reply(b._1.id, th, rep)
      // while any comment is visible, the thread is visible and visible comments have history
      _ <- e.comments.deleteComment(ann._1.id, op)
      stillThread <- sql"SELECT status FROM thread WHERE id = ${th.value}".query[String].unique.transact(xa)
      stillRev <- e.repo.revisions(rep.id)
      _ <- e.setStatus(rep.id, "hidden")
      goneThread <- sql"SELECT status FROM thread WHERE id = ${th.value}".query[String].unique.transact(xa)
      r1 <- e.repo.revisions(op)
      r2 <- e.repo.revisions(rep.id)
      bad <- sql"""SELECT count(*) FROM comment c JOIN thread t ON t.id = c.thread_id
                   WHERE c.status = 'visible' AND t.status <> 'visible'""".query[Long].unique.transact(xa)
    } yield {
      assertEquals(stillThread, "visible")
      assertEquals(found(stillRev).map(_.body.value), List("reply"))
      assertNotEquals(goneThread, "visible")
      assertEquals(List(r1, r2), List.fill(2)(RevisionsLookup.Gone))
      assertEquals(bad, 0L)
    }
  }
}
