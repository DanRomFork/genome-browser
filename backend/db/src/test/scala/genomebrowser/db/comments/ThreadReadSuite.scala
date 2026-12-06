package genomebrowser.db.comments

import doobie.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.util.UUID
import scala.concurrent.duration.*

class ThreadReadSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def found(r: ThreadLookup): ThreadDetail = r match {
    case ThreadLookup.Found(d) => d
    case other                 => fail(s"expected Found, got $other")
  }

  private def opened(e: Env, who: UserId, body: String): cats.effect.IO[ThreadId] = {
    val req = newThread(body = body)
    e.comments.createThread(who, req).as(req.id)
  }

  private def statuses(d: ThreadDetail) = d.comments.map(_.status)

  dbTest("Found: comments in sequence order, authors, and mine for the viewer only") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      id <- opened(e, a._1.id, "first")
      _ <- e.addComment(id, b._1.id, "second")
      _ <- e.addComment(id, a._1.id, "third")
      asAnn <- e.repo.thread(id, Some(a._1.id)).map(found)
      asBob <- e.repo.thread(id, Some(b._1.id)).map(found)
      anon <- e.repo.thread(id, None).map(found)
      inv <- e.invariants
    } yield {
      assertEquals(asAnn.comments.flatMap(_.body.map(_.value)), List("first", "second", "third"))
      assertEquals(asAnn.commentCount, 3)
      assertEquals(
        asAnn.comments.flatMap(_.author),
        List(Author.Named(a._1.displayName), Author.Named(b._1.displayName), Author.Named(a._1.displayName))
      )
      assertEquals(asAnn.comments.map(_.mine), List(true, false, true))
      assertEquals(asBob.comments.map(_.mine), List(false, true, false))
      assertEquals(anon.comments.map(_.mine), List(false, false, false))
      assertEquals(inv, Nil)
    }
  }

  dbTest("placeholders: removed comments before a later visible one are shown without body or author") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      id <- opened(e, a._1.id, "first")
      _ <- e.addComment(id, b._1.id, "secret deleted body", "deleted")
      _ <- e.addComment(id, b._1.id, "secret hidden body", "hidden")
      _ <- e.addComment(id, a._1.id, "visible last")
      _ <- e.addComment(id, b._1.id, "trailing deleted", "deleted")
      _ <- e.addComment(id, b._1.id, "trailing hidden", "hidden")
      d <- e.repo.thread(id, Some(b._1.id)).map(found)
      inv <- e.invariants
    } yield {
      assertEquals(
        statuses(d),
        List(CommentStatus.Visible, CommentStatus.Deleted, CommentStatus.Hidden, CommentStatus.Visible)
      )
      assertEquals(d.comments.map(_.body.map(_.value)), List(Some("first"), None, None, Some("visible last")))
      assertEquals(d.comments.map(_.author.isDefined), List(true, false, false, true))
      // The viewer wrote the placeholders but never sees them as theirs.
      assertEquals(d.comments.map(_.mine), List(false, false, false, false))
      assertEquals(d.commentCount, 2)
      assertEquals(inv, Nil)
    }
  }

  dbTest("a deleted opening comment before a visible reply is a placeholder") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      req = newThread(body = "opening")
      opening <- e.comments.createThread(a._1.id, req).map {
        case CreateThreadResult.Created(d) => d.comments.head.id
        case o                             => fail(s"$o")
      }
      _ <- e.addComment(req.id, b._1.id, "reply")
      _ <- e.setStatus(opening, "deleted")
      d <- e.repo.thread(req.id, None).map(found)
      preview <- e.n(
        s"SELECT count(*) FROM thread WHERE id = '${req.id.value}' AND preview = 'reply' AND preview_author_id = ${b._1.id.value}"
      )
      inv <- e.invariants
    } yield {
      assertEquals(statuses(d), List(CommentStatus.Deleted, CommentStatus.Visible))
      assertEquals(d.commentCount, 1)
      assertEquals(preview, 1L)
      assertEquals(inv, Nil)
    }
  }

  dbTest("author of a deleted account is shown as DeletedUser, others stay named") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      id <- opened(e, a._1.id, "first")
      _ <- e.addComment(id, b._1.id, "from bob")
      del <- e.accounts.deleteAccount(AuthenticatedUser(b._1, b._2.hash), Pw)
      d <- e.repo.thread(id, Some(a._1.id)).map(found)
    } yield {
      assertEquals(del, DeleteAccountResult.Deleted)
      assertEquals(d.comments.flatMap(_.author), List(Author.Named(a._1.displayName), Author.DeletedUser))
      assertEquals(d.comments.map(_.mine), List(true, false))
      assertEquals(d.commentCount, 2)
    }
  }

  dbTest("NotFound for an unknown id") { xa =>
    for {
      e <- env(xa)
      r <- e.repo.thread(ThreadId(UUID.randomUUID()), None)
    } yield assertEquals(r, ThreadLookup.NotFound)
  }

  for (status <- List("hidden", "deleted"))
    dbTest(s"Gone for a $status thread, for any viewer") { xa =>
      for {
        e <- env(xa)
        a <- e.user("ann@example.org", "Ann")
        req = newThread()
        opening <- e.comments.createThread(a._1.id, req).map {
          case CreateThreadResult.Created(d) => d.comments.head.id
          case o                             => fail(s"$o")
        }
        _ <- e.setStatus(opening, status)
        anon <- e.repo.thread(req.id, None)
        owner <- e.repo.thread(req.id, Some(a._1.id))
      } yield {
        assertEquals(anon, ThreadLookup.Gone)
        assertEquals(owner, ThreadLookup.Gone)
      }
    }

  dbTest("a thread with only a hidden comment after the opening one stays visible and shows no trailing placeholder") {
    xa =>
      for {
        e <- env(xa)
        a <- e.user("ann@example.org", "Ann")
        id <- opened(e, a._1.id, "first")
        _ <- e.addComment(id, a._1.id, "to be hidden", "hidden")
        d <- e.repo.thread(id, None).map(found)
      } yield {
        assertEquals(statuses(d), List(CommentStatus.Visible))
        assertEquals(d.commentCount, 1)
      }
  }

  dbTest("threadRows: comments in seq order, header repeated, named and deleted authors") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      id <- opened(e, a._1.id, "first")
      _ <- e.addComment(id, b._1.id, "second")
      _ <- e.addComment(id, a._1.id, "third")
      _ <- e.accounts.deleteAccount(AuthenticatedUser(b._1, b._2.hash), Pw)
      rows <- CommentSql.threadRows(id.value).to[List].transact(xa)
    } yield {
      assertEquals(rows.map(_._1).distinct.size, 1)
      val cs = rows.flatMap(_._2)
      assertEquals(cs.size, 3)
      assertEquals(cs.map(_.body), List("first", "second", "third"))
      assertEquals(cs.map(_.authorStatus), List("active", "deleted", "active"))
      assertEquals(cs.map(_.authorId), List(a._1.id.value, b._1.id.value, a._1.id.value))
      assertEquals(cs.head.authorName, Some("Ann"))
      assertEquals(rows.head._1.commentCount, 3)
    }
  }

  dbTest("threadRows: a thread without comment rows yields one row with no comment") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      id <- opened(e, a._1.id, "first")
      _ <- e.exec(s"DELETE FROM comment WHERE thread_id = '${id.value}'")
      rows <- CommentSql.threadRows(id.value).to[List].transact(xa)
      none <- CommentSql.threadRows(UUID.randomUUID()).to[List].transact(xa)
    } yield {
      assertEquals(rows.map(_._2), List(None))
      assertEquals(none, Nil)
    }
  }

  for (status <- List("hidden", "deleted"))
    dbTest(s"Gone for a $status thread even when a comment row would fail decoding") { xa =>
      for {
        e <- env(xa)
        a <- e.user("ann@example.org", "Ann")
        id <- opened(e, a._1.id, "first")
        // A control character the domain rejects; the schema only checks the length.
        _ <- e.exec(s"UPDATE comment SET body = 'bad' || chr(1) || 'body' WHERE thread_id = '${id.value}'")
        _ <- e.exec(
          s"UPDATE thread SET status = '$status', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = '${id.value}'"
        )
        r <- e.repo.thread(id, None)
      } yield assertEquals(r, ThreadLookup.Gone)
    }
}
