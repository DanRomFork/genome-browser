package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.Accession
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** B4.9: the thread list page queries. */
class ThreadListSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("check threadPageFirst")(check(CommentSql.threadPageFirst(1L)))
  test("check threadPageAfter")(check(CommentSql.threadPageAfter(1L, t, UUID.randomUUID())))

  private def acc(s: String) = Accession.from(s).fold(e => sys.error(e.message), identity)

  private def list(e: Env, after: Option[ThreadCursor] = None, asm: String = Asm) =
    e.repo.listThreads(acc(asm), after)

  private def page(r: Option[ThreadPage]): ThreadPage = r.getOrElse(fail("unknown assembly"))

  /** Walks every page; returns the pages. */
  private def walk(e: Env): IO[List[ThreadPage]] = {
    def go(after: Option[ThreadCursor], acc: List[ThreadPage]): IO[List[ThreadPage]] =
      list(e, after).flatMap { r =>
        val p = page(r)
        p.next match {
          case Some(c) if acc.size < 20 => go(Some(c), p :: acc)
          case _                        => IO.pure((p :: acc).reverse)
        }
      }
    go(None, Nil)
  }

  private def tid(g: Int) = UUID.fromString(s"60000000-0000-0000-0000-${"%012d".format(g)}")

  /** n visible threads, ids 1..n; activity = base + g seconds (distinct) or all equal when `distinct` is false. */
  private def bulk(xa: Transactor[IO], user: Long, n: Int, distinct: Boolean = true, asm: String = Asm): IO[Unit] =
    (for {
      aid <- sql"SELECT id FROM assembly WHERE accession = $asm".query[Long].unique
      sid <- sql"SELECT id FROM sequence WHERE assembly_id = $aid ORDER BY id LIMIT 1".query[Long].unique
      act = if (distinct) s"'$t'::timestamptz + g * interval '1 second'" else s"'$t'::timestamptz"
      pre = if (asm == Asm) "60000000" else "61000000"
      _ <- Fragment
        .const(s"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id)
              SELECT ('$pre-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $user, '$t', $act, 'visible', 1, 'p' || g, $user
              FROM generate_series(1, $n) g""")
        .update
        .run
      _ <- Fragment
        .const(s"""INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible)
              SELECT ('$pre-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $aid, $sid,
                     int8range(g, g + 3), 'original', '$t', true, true
              FROM generate_series(1, $n) g""")
        .update
        .run
    } yield ()).transact(xa)

  private def ids(p: ThreadPage): List[UUID] = p.threads.map(_.id.value)

  dbTest("120 distinct-time threads: pages 50, 50, 20, no next on the last, no gaps or duplicates, newest first") {
    xa =>
      for {
        e <- env(xa)
        u <- e.user("a@example.org")
        _ <- bulk(xa, u._1.id.value, 120)
        ps <- walk(e)
      } yield {
        assertEquals(ps.map(_.threads.size), List(50, 50, 20))
        assertEquals(ps.map(_.next.isDefined), List(true, true, false))
        assertEquals(ps.flatMap(ids), (1 to 120).reverse.map(tid).toList)
        val all = ps.flatMap(_.threads)
        assert(all.map(_.lastActivityAt).sliding(2).forall { case List(a, b) => a.isAfter(b); case _ => true })
        // the cursor is the last thread of the page
        assertEquals(ps.head.next, Some(ThreadCursor(ps.head.threads.last.lastActivityAt, ps.head.threads.last.id)))
      }
  }

  dbTest("equal last_activity_at: ordered by id descending, paging across the tie") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 120, distinct = false)
      ps <- walk(e)
    } yield {
      assertEquals(ps.map(_.threads.size), List(50, 50, 20))
      assertEquals(ps.flatMap(ids), (1 to 120).reverse.map(tid).toList)
    }
  }

  dbTest("exactly 50 threads: one page, no next cursor; 51: next cursor and a one-thread second page") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 50)
      fifty <- list(e).map(page)
      _ <- bulk(xa, u._1.id.value, 1, asm = Asm2) // other assembly does not count
      still <- list(e).map(page)
      op <- e.comments.createThread(u._1.id, newThread())
      p1 <- list(e).map(page)
      p2 <- list(e, p1.next).map(page)
    } yield {
      assertEquals(fifty.threads.size, 50)
      assertEquals(fifty.next, None)
      assertEquals(still.next, None)
      assert(op.isInstanceOf[CreateThreadResult.Created], op.toString)
      assertEquals(p1.threads.size, 50)
      assert(p1.next.isDefined)
      assertEquals(p2.threads.size, 1)
      assertEquals(p2.next, None)
    }
  }

  dbTest("a reply moves a thread to the front") { xa =>
    for {
      e <- env(xa)
      a <- e.user("a@example.org", "Ann")
      b <- e.user("b@example.org", "Bob")
      reqs = List(1, 2, 3).map(i => newThread(start = i * 10L, end = i * 10L + 5))
      _ <- reqs.traverse_(r => e.clock.advance(java.time.Duration.ofMinutes(1)) *> e.comments.createThread(a._1.id, r))
      before <- list(e).map(page)
      _ <- e.clock.advance(java.time.Duration.ofMinutes(1))
      r <- e.comments.reply(
        b._1.id,
        reqs.head.id,
        NewReply(CommentId(UUID.randomUUID()), CommentBody.from("late reply").fold(x => fail(x.message), identity))
      )
      after <- list(e).map(page)
    } yield {
      assert(r.isInstanceOf[ReplyResult.Created], r.toString)
      assertEquals(ids(before), reqs.reverse.map(_.id.value))
      assertEquals(ids(after), List(reqs(0), reqs(2), reqs(1)).map(_.id.value))
      assertEquals(after.threads.head.commentCount, 2)
      assertEquals(after.threads.head.preview, "Is this exon real?")
    }
  }

  dbTest("hidden and deleted threads and other assemblies' threads are excluded") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 6)
      _ <- bulk(xa, u._1.id.value, 3, asm = Asm2)
      _ <- e.exec(
        s"UPDATE thread SET status = 'hidden', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = '${tid(2)}'"
      )
      _ <- e.exec(
        s"UPDATE thread SET status = 'deleted', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = '${tid(4)}'"
      )
      _ <- e.exec(s"UPDATE anchor_version SET thread_visible = false WHERE thread_id IN ('${tid(2)}', '${tid(4)}')")
      p <- list(e).map(page)
      q <- list(e, asm = Asm2).map(page)
    } yield {
      assertEquals(ids(p), List(6, 5, 3, 1).map(tid))
      assertEquals(q.threads.size, 3)
      assert(q.threads.forall(x => !ids(p).contains(x.id.value)))
    }
  }

  dbTest("unknown assembly is None; empty assembly is an empty page") { xa =>
    for {
      e <- env(xa)
      none <- list(e, asm = "GCF_999999999.1")
      empty <- list(e)
    } yield {
      assertEquals(none, None)
      assertEquals(empty, Some(ThreadPage(Nil, None)))
    }
  }

  dbTest("a cursor past the end gives an empty page without next") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 5)
      before <- list(e, Some(ThreadCursor(t.minusSeconds(100), ThreadId(tid(1)))))
      atEnd <- list(e, Some(ThreadCursor(t.plusSeconds(1), ThreadId(tid(1))))) // oldest thread itself
      ancient <- list(e, Some(ThreadCursor(Instant.EPOCH, ThreadId(UUID.randomUUID()))))
    } yield {
      assertEquals(before, Some(ThreadPage(Nil, None)))
      assertEquals(atEnd, Some(ThreadPage(Nil, None)))
      assertEquals(ancient, Some(ThreadPage(Nil, None)))
    }
  }

  dbTest("summaries carry preview, author (including a deleted user) and feature label") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      r1 <- e.comments.createThread(
        a._1.id,
        newThread(start = FeatureStart, end = FeatureEnd, body = "  Is this\n exon real?  ", feature = Some(Feature))
      )
      _ <- e.clock.advance(java.time.Duration.ofMinutes(1))
      r2 <- e.comments.createThread(b._1.id, newThread(start = 300, end = 400, body = "plain"))
      before <- list(e).map(page)
      del <- e.accounts.deleteAccount(
        AuthenticatedUser(b._1, b._2.hash),
        genomebrowser.db.accounts.AccountTestSupport.Pw
      )
      after <- list(e).map(page)
    } yield {
      assert(r1.isInstanceOf[CreateThreadResult.Created] && r2.isInstanceOf[CreateThreadResult.Created])
      assertEquals(before.threads.map(_.preview), List("plain", "Is this exon real?"))
      assertEquals(before.threads.map(_.author), List(Author.Named(b._1.displayName), Author.Named(a._1.displayName)))
      assertEquals(before.threads.map(_.featureLabel), List(None, Some(Exon2Label)))
      assertEquals(
        before.threads.map(x => (x.sequence.value, x.span.start, x.span.end)).last,
        (Seq1, FeatureStart, FeatureEnd)
      )
      assertEquals(del, DeleteAccountResult.Deleted)
      assertEquals(after.threads.map(_.author), List(Author.DeletedUser, Author.Named(a._1.displayName)))
      assertEquals(after.threads.map(_.preview), List("plain", "Is this exon real?"))
    }
  }

  // the real SQL text with `?` placeholders numbered $1, $2, ...
  private def numbered(sql: String): String = {
    val parts = sql.split("\\?", -1)
    parts.zipWithIndex.map { case (part, i) => if (i == 0) part else s"$$$i$part" }.mkString
  }

  private def explain(xa: Transactor[IO], name: String, sql: String, types: String, args: String): IO[List[String]] =
    (for {
      _ <- Fragment.const(s"PREPARE $name($types) AS ${numbered(sql)}").update.run
      p <- Fragment.const(s"EXPLAIN EXECUTE $name($args)").query[String].to[List]
      _ <- Fragment.const(s"DEALLOCATE $name").update.run
    } yield p).transact(xa)

  dbTest("plan: both statements read thread_activity") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 3000)
      _ <- bulk(xa, u._1.id.value, 3000, asm = Asm2)
      _ <- e.exec("ANALYZE thread")
      _ <- e.exec("ANALYZE anchor_version")
      aid <- sql"SELECT id FROM assembly WHERE accession = $Asm".query[Long].unique.transact(xa)
      first <- explain(xa, "tp_first", CommentSql.threadPageFirst(1L).sql, "bigint", s"$aid")
      after <- explain(
        xa,
        "tp_after",
        CommentSql.threadPageAfter(1L, t, UUID.randomUUID()).sql,
        "bigint, timestamptz, uuid",
        s"$aid, '${t.plusSeconds(1500)}', '${tid(1500)}'"
      )
    } yield {
      assert(first.exists(_.contains("thread_activity")), first.mkString("\n"))
      assert(after.exists(_.contains("thread_activity")), after.mkString("\n"))
    }
  }
}
