package genomebrowser.db.comments

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import doobie.munit.analysisspec.IOChecker
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.Pw
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.Span
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** B4.5: the marker region query and its bin fallback. */
class MarkersSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("check markerThreads")(check(CommentSql.markerThreads(1L, 0L, 10L)))
  test("check markerBins")(check(CommentSql.markerBins(1L, 0L, 10L, 1L)))

  private def acc(s: String) = Accession.from(s).fold(e => sys.error(e.message), identity)
  private def sn(s: String) = SequenceName.from(s).fold(e => sys.error(e.message), identity)

  private def mk(e: Env, start: Long, end: Long, asm: String = Asm, seq: String = Seq1) =
    e.repo.markers(acc(asm), sn(seq), start, end)

  private def threads(r: MarkersResult): List[ThreadSummary] = r match {
    case MarkersResult.Threads(ts) => ts
    case other                     => fail(s"expected Threads, got $other")
  }
  private def bins(r: MarkersResult): List[MarkerBin] = r match {
    case MarkersResult.Bins(bs) => bs
    case other                  => fail(s"expected Bins, got $other")
  }
  private def spans(r: MarkersResult): List[(Long, Long)] = threads(r).map(x => (x.span.start, x.span.end))

  private def open(
      e: Env,
      who: UserId,
      start: Long,
      end: Long,
      seq: String = Seq1,
      asm: String = Asm,
      body: String = "hello"
  ): IO[ThreadId] = {
    val req = newThread(assembly = asm, sequence = seq, start = start, end = end, body = body)
    e.comments.createThread(who, req).as(req.id)
  }

  private def sequenceId(name: String): ConnectionIO[Long] =
    sql"SELECT s.id FROM sequence s JOIN assembly a ON a.id = s.assembly_id WHERE s.name = $name AND a.accession = $Asm"
      .query[Long]
      .unique

  private val assemblyId: ConnectionIO[Long] =
    sql"SELECT id FROM assembly WHERE accession = $Asm".query[Long].unique

  private val InsertThreadColumns =
    "id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id"
  private val InsertAnchorColumns =
    "thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible"

  /** One visible thread with a current anchor [start, end) on the first sequence, via SQL. */
  private def insertThread(user: Long, start: Long, end: Long): ConnectionIO[UUID] =
    for {
      sid <- sequenceId(Seq1)
      aid <- assemblyId
      id = UUID.randomUUID()
      _ <-
        sql"""INSERT INTO thread (${Fragment.const(
            InsertThreadColumns
          )}) VALUES ($id, $user, $t, $t, 'visible', 1, 'p', $user)""".update.run
      _ <- sql"""INSERT INTO anchor_version (${Fragment.const(InsertAnchorColumns)})
                 VALUES ($id, $aid, $sid, int8range($start, $end), 'original', $t, true, true)""".update.run
    } yield id

  /** n visible threads on the first sequence with the given starts, via SQL (the rate limit forbids using the service).
    */
  private def bulk(xa: Transactor[IO], user: Long, n: Int, startExpr: String, len: Long = 3): IO[Unit] =
    (for {
      sid <- sequenceId(Seq1)
      aid <- assemblyId
      _ <- Fragment
        .const(s"""INSERT INTO thread ($InsertThreadColumns)
              SELECT ('40000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $user, '$t', '$t', 'visible', 1, 'p', $user
              FROM generate_series(1, $n) g""")
        .update
        .run
      _ <- Fragment
        .const(s"""INSERT INTO anchor_version ($InsertAnchorColumns)
              SELECT ('40000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $aid, $sid,
                     int8range(($startExpr)::bigint, ($startExpr)::bigint + $len), 'original', '$t', true, true
              FROM generate_series(1, $n) g""")
        .update
        .run
    } yield ()).transact(xa)

  dbTest("half-open overlap: touching ends excluded, one base of overlap included") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- open(e, u._1.id, 10, 20)
      touchHi <- mk(e, 20, 30)
      oneIn <- mk(e, 19, 20)
      touchLo <- mk(e, 0, 10)
      lowIn <- mk(e, 0, 11)
      inside <- mk(e, 12, 13)
      cover <- mk(e, 0, 5000)
    } yield {
      assertEquals(spans(touchHi), Nil)
      assertEquals(spans(oneIn), List((10L, 20L)))
      assertEquals(spans(touchLo), Nil)
      assertEquals(spans(lowIn), List((10L, 20L)))
      assertEquals(spans(inside), List((10L, 20L)))
      assertEquals(spans(cover), List((10L, 20L)))
    }
  }

  dbTest("single-base and last-base threads") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- open(e, u._1.id, 0, 1)
      _ <- open(e, u._1.id, 4999, 5000)
      first <- mk(e, 0, 1)
      firstMiss <- mk(e, 1, 2)
      last <- mk(e, 4999, 5000)
      lastMiss <- mk(e, 4990, 4999)
    } yield {
      assertEquals(spans(first), List((0L, 1L)))
      assertEquals(spans(firstMiss), Nil)
      assertEquals(spans(last), List((4999L, 5000L)))
      assertEquals(spans(lastMiss), Nil)
    }
  }

  dbTest("clamping: end past the sequence, negative start, start beyond the end, start = end") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- open(e, u._1.id, 4900, 5000)
      _ <- open(e, u._1.id, 0, 10)
      past <- mk(e, 4000, 5000 + 435)
      neg <- mk(e, -5, 5)
      negBig <- mk(e, Long.MinValue, 5)
      allBig <- mk(e, 0, Long.MaxValue)
      beyond <- mk(e, 5000, 6000)
      way <- mk(e, 7000, 8000)
      empty <- mk(e, 4950, 4950)
      zero <- mk(e, 0, 0)
    } yield {
      assertEquals(spans(past), List((4900L, 5000L)))
      assertEquals(spans(neg), List((0L, 10L)))
      assertEquals(spans(negBig), List((0L, 10L)))
      assertEquals(spans(allBig), List((0L, 10L), (4900L, 5000L)))
      assertEquals(beyond, MarkersResult.Threads(Nil))
      assertEquals(way, MarkersResult.Threads(Nil))
      assertEquals(empty, MarkersResult.Threads(Nil))
      assertEquals(zero, MarkersResult.Threads(Nil))
    }
  }

  dbTest("alias resolves; unknown assembly and sequence") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- open(e, u._1.id, 10, 20)
      byName <- mk(e, 0, 100)
      byAlias <- mk(e, 0, 100, seq = "chr1")
      byNum <- mk(e, 0, 100, seq = "1")
      noAsm <- mk(e, 0, 100, asm = "GCF_999999999.1")
      noSeq <- mk(e, 0, 100, seq = "nope")
    } yield {
      assertEquals(byAlias, byName)
      assertEquals(byNum, byName)
      assertEquals(threads(byAlias).map(_.sequence.value), List(Seq1))
      assertEquals(noAsm, MarkersResult.UnknownAssembly)
      assertEquals(noSeq, MarkersResult.UnknownSequence)
    }
  }

  dbTest("hidden and deleted threads, other sequences, other assemblies and non-current anchors are excluded") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      keep <- open(e, u._1.id, 10, 20)
      hid <- open(e, u._1.id, 10, 20)
      del <- open(e, u._1.id, 10, 20)
      _ <- open(e, u._1.id, 10, 20, seq = Seq2)
      _ <- open(e, u._1.id, 10, 20, asm = Asm2)
      moved <- open(e, u._1.id, 10, 20)
      cid = (t: ThreadId) =>
        sql"SELECT id FROM comment WHERE thread_id = ${t.value}".query[UUID].unique.transact(xa).map(CommentId(_))
      hc <- cid(hid)
      dc <- cid(del)
      _ <- e.setStatus(hc, "hidden")
      _ <- e.setStatus(dc, "deleted")
      // a second, non-current anchor on the same sequence for `moved`, and move its current one away
      aid <- assemblyId.transact(xa)
      sid <- sequenceId(Seq1).transact(xa)
      _ <- sql"""UPDATE anchor_version SET is_current = false WHERE thread_id = ${moved.value}""".update.run
        .transact(xa)
      _ <-
        sql"""INSERT INTO anchor_version (${Fragment.const(InsertAnchorColumns)})
                 VALUES (${moved.value}, $aid, $sid, int8range(3000, 3100), 'liftover', $t, true, true)""".update.run
          .transact(xa)
      r <- mk(e, 0, 5000)
      old <- mk(e, 0, 1000)
      newer <- mk(e, 2999, 3100)
      other <- mk(e, 0, 5000, seq = Seq2)
    } yield {
      assertEquals(threads(r).map(_.id), List(keep, moved))
      assertEquals(spans(old), List((10L, 20L)))
      assertEquals(threads(newer).map(_.id), List(moved))
      assertEquals(threads(other).size, 1)
    }
  }

  dbTest("ordering: start, then end, then id") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      c <- open(e, u._1.id, 50, 60)
      a1 <- open(e, u._1.id, 10, 30)
      a2 <- open(e, u._1.id, 10, 20)
      a3 <- open(e, u._1.id, 10, 20)
      b <- open(e, u._1.id, 30, 40)
      r <- mk(e, 0, 100)
    } yield {
      val got = threads(r)
      assertEquals(
        got.map(x => (x.span.start, x.span.end)),
        List((10L, 20L), (10L, 20L), (10L, 30L), (30L, 40L), (50L, 60L))
      )
      val tie = got.take(2).map(_.id.value.toString)
      assertEquals(tie, tie.sorted)
      assertEquals(got.drop(2).map(_.id), List(a1, b, c))
      assertEquals(got.take(2).map(_.id).toSet, Set(a2, a3))
    }
  }

  dbTest("ThreadSummary contents: preview, count, author, feature label, times") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      req = newThread(start = FeatureStart, end = FeatureEnd, body = "  first\n\nbody   here ", feature = Some(Feature))
      _ <- e.comments.createThread(a._1.id, req)
      _ <- e.addComment(req.id, b._1.id, "second")
      plain <- open(e, b._1.id, 900, 1000, body = "plain")
      r <- mk(e, 0, 1000).map(threads)
      _ <- e.accounts.deleteAccount(AuthenticatedUser(b._1, b._2.hash), Pw)
      after <- mk(e, 0, 1000).map(threads)
    } yield {
      val first = r.head
      assertEquals(first.id, req.id)
      assertEquals(first.sequence.value, Seq1)
      assertEquals(first.span, Span.from(FeatureStart, FeatureEnd).toOption.get)
      assertEquals(first.preview, "first body here")
      assertEquals(first.commentCount, 2)
      assertEquals(first.author, Author.Named(a._1.displayName))
      assertEquals(first.featureLabel, Some(Exon2Label))
      assertEquals(first.createdAt, t)
      assert(!first.lastActivityAt.isBefore(first.createdAt))
      assertEquals(r(1).id, plain)
      assertEquals(r(1).featureLabel, None)
      assertEquals(r(1).author, Author.Named(b._1.displayName))
      assertEquals(after(1).author, Author.DeletedUser)
      assertEquals(after(0).author, Author.Named(a._1.displayName))
    }
  }

  dbTest("preview and author move to the first visible comment when the opener is deleted") { xa =>
    for {
      e <- env(xa)
      a <- e.user("ann@example.org", "Ann")
      b <- e.user("bob@example.org", "Bob")
      id <- open(e, a._1.id, 10, 20, body = "opening")
      _ <- e.addComment(id, b._1.id, "reply")
      first <- sql"SELECT id FROM comment WHERE thread_id = ${id.value} ORDER BY seq LIMIT 1"
        .query[UUID]
        .unique
        .transact(xa)
      _ <- e.setStatus(CommentId(first), "deleted")
      r <- mk(e, 0, 100).map(threads)
    } yield {
      assertEquals(r.map(_.preview), List("reply"))
      assertEquals(r.map(_.author), List(Author.Named(b._1.displayName)))
      assertEquals(r.map(_.commentCount), List(1))
    }
  }

  dbTest("exactly 500 overlapping threads are returned as threads, 501 as bins") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 500, "g * 9 - 9")
      r500 <- mk(e, 0, 5000)
      _ <- insertThread(u._1.id.value, 4000, 4003).transact(xa)
      r501 <- mk(e, 0, 5000)
    } yield {
      assertEquals(threads(r500).size, 500)
      assertEquals(threads(r500).map(_.span.start), threads(r500).map(_.span.start).sorted)
      assertEquals(bins(r501).map(_.count).sum, 501)
    }
  }

  // G-DB1: threads that only touch the region never count towards the 500 limit.
  dbTest("touching threads do not count: 500 overlapping + 2 touching are threads, 501 + 2 are bins of 501") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      // 500 threads [s, s + 3) with s in 1000..1899, all inside [1000, 2000)
      _ <- bulk(xa, u._1.id.value, 500, "1000 + (g % 900)")
      lo <- insertThread(u._1.id.value, 900, 1000).transact(xa)
      hi <- insertThread(u._1.id.value, 2000, 2100).transact(xa)
      r500 <- mk(e, 1000, 2000)
      _ <- insertThread(u._1.id.value, 1500, 1503).transact(xa)
      r501 <- mk(e, 1000, 2000)
    } yield {
      val ts = threads(r500)
      assertEquals(ts.size, 500)
      assert(!ts.exists(x => x.id.value == lo || x.id.value == hi), "a touching thread was returned")
      assert(ts.forall(x => x.span.start < 2000 && x.span.end > 1000))
      assertEquals(bins(r501).map(_.count).sum, 501)
    }
  }

  dbTest("500 + 1 hidden thread is still threads: only visible threads count") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 500, "g * 9 - 9")
      _ <- insertThread(u._1.id.value, 4000, 4003).transact(xa)
      _ <-
        sql"UPDATE thread SET status = 'hidden', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = '40000000-0000-0000-0000-000000000001'".update.run
          .transact(xa)
      r <- mk(e, 0, 5000)
    } yield assertEquals(threads(r).size, 500)
  }

  dbTest("bins tile the clamped region; each thread counts in the bin of max(start, lo)") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      // 800 threads starting at 0, 4, ..., 3196 (3 bases long), plus one at 4000
      _ <- bulk(xa, u._1.id.value, 800, "g * 4 - 4")
      _ <- insertThread(u._1.id.value, 4000, 4003).transact(xa)
      full <- mk(e, 0, 5000 + 77).map(bins)
      // region [1000, 4004): width = ceil(3004/100) = 31
      part <- mk(e, 1000, 4004).map(bins)
    } yield {
      val starts = (0 until 800).map(i => i * 4L) :+ 4000L
      assertEquals(full.map(_.count).sum, 801)
      // width 50 for [0,5000): aligned to the width, ascending, no empty bins, at most 100
      assert(full.size <= 100)
      full.foreach { b =>
        assertEquals(b.span.start % 50, 0L)
        assertEquals(b.span.end, math.min(b.span.start + 50, 5000L))
        assert(b.count >= 1)
      }
      assertEquals(full.map(_.span.start), full.map(_.span.start).sorted.distinct)
      assertEquals(
        full.map(b => b.span.start / 50 -> b.count).toMap,
        starts.groupBy(_ / 50).view.mapValues(_.size).toMap
      )

      // partial region: a thread that starts before 1000 but reaches into it counts in bin 0
      val inRegion = starts.filter(s => s < 4004 && s + 3 > 1000)
      assertEquals(part.map(_.count).sum, inRegion.size)
      val expected = inRegion.groupBy(s => (math.max(s, 1000L) - 1000) / 31).view.mapValues(_.size).toMap
      assertEquals(part.map(b => (b.span.start - 1000) / 31 -> b.count).toMap, expected)
      assertEquals(part.head.span.start, 1000L)
      part.foreach(b => assertEquals((b.span.start - 1000) % 31, 0L))
      assertEquals(part.last.span.end, 4004L) // the bin holding the thread at 4000 is clipped to the region end
    }
  }

  dbTest("a thread starting before lo counts in bin 0") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      // 501 threads [1000 + g, 1003 + g) for g = 1..501, plus one straddler [900, 1100) that starts before lo
      _ <- bulk(xa, u._1.id.value, 501, "1000 + g")
      _ <- insertThread(u._1.id.value, 900, 1100).transact(xa)
      // region [1000, 1600): width 6; the straddler starts at 900 < lo so it counts in bin 0 (start 1000)
      bs <- mk(e, 1000, 1600).map(bins)
      one <- mk(e, 1000, 1600)
    } yield {
      assertEquals(bs.map(_.count).sum, 502)
      assertEquals(bs.head.span, Span.from(1000, 1006).toOption.get)
      // threads 1001..1005 start in bin 0 ([1000,1006)) plus the straddler
      assertEquals(bs.head.count, 6)
      assert(one.isInstanceOf[MarkersResult.Bins])
    }
  }

  dbTest("a tiny region with many threads gives width 1 bins") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 600, "1000 + (g % 50)", len = 5)
      bs <- mk(e, 1000, 1050).map(bins)
    } yield {
      assertEquals(bs.size, 50)
      bs.foreach(b => assertEquals(b.span.end - b.span.start, 1L))
      assertEquals(bs.map(_.count).sum, 600)
      assertEquals(bs.head.span.start, 1000L)
      assertEquals(bs.last.span.end, 1050L)
    }
  }

  dbTest("bins near the sequence end are clamped to the length") { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 501, "4990 + (g % 7)", len = 2)
      bs <- mk(e, 4000, 5000 + 435).map(bins)
    } yield {
      assertEquals(bs.map(_.count).sum, 501)
      assert(bs.forall(_.span.end <= 5000L), bs.toString)
    }
  }

  // the real SQL text with `?` placeholders numbered $1, $2, ... in order of appearance
  private def numbered: String = {
    val parts = CommentSql.markerThreads(1L, 0L, 1L).sql.split("\\?", -1)
    parts.zipWithIndex.map { case (part, i) => if (i == 0) part else s"$$$i$part" }.mkString
  }

  dbTest(
    "plan: markerThreads with bound bigint parameters uses anchor_region with sequence_id in the index condition"
  ) { xa =>
    for {
      e <- env(xa)
      u <- e.user("a@example.org")
      _ <- bulk(xa, u._1.id.value, 4000, "g * 10")
      sid <- sequenceId(Seq1).transact(xa)
      sid2 <- sequenceId(Seq2).transact(xa)
      aid <- assemblyId.transact(xa)
      // spread real rows over the second sequence too so the planner has a choice
      _ <- Fragment
        .const(s"""INSERT INTO anchor_version ($InsertAnchorColumns)
                SELECT ('40000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $aid, $sid2, int8range(g * 10 + 1, g * 10 + 4), 'liftover', '$t', false, true
                FROM generate_series(1, 3000) g""")
        .update
        .run
        .transact(xa)
      _ <- Fragment.const("ANALYZE anchor_version").update.run.transact(xa)
      _ <- Fragment.const("ANALYZE thread").update.run.transact(xa)
      // EXPLAIN the production statement itself, prepared with bigint parameters (as the driver binds them)
      plan <- (for {
        _ <- Fragment.const(s"PREPARE marker_plan(bigint, bigint, bigint) AS $numbered").update.run
        p <- Fragment.const(s"EXPLAIN EXECUTE marker_plan($sid, 1000, 1100)").query[String].to[List]
        _ <- Fragment.const("DEALLOCATE marker_plan").update.run
      } yield p).transact(xa)
    } yield {
      val text = plan.mkString("\n")
      assert(text.contains("anchor_region"), text)
      // The node's own condition: the Index Cond line right under the anchor_region scan (a leaf node, so it ends
      // at the next plan node). Other nodes, such as the sequence lookup, have their own Index Cond lines.
      val cond = plan
        .dropWhile(!_.contains("anchor_region"))
        .drop(1)
        .takeWhile(!_.contains("->"))
        .find(_.contains("Index Cond"))
        .getOrElse(fail(s"no index condition under anchor_region in:\n$text"))
      assert(cond.contains("sequence_id"), text)
      assert(cond.contains("span"), text)
    }
  }
}
