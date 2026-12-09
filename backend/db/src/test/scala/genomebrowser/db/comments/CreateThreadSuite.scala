package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.Span
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

class CreateThreadSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def created(r: CreateThreadResult): ThreadDetail = r match {
    case CreateThreadResult.Created(d) => d
    case other                         => fail(s"expected Created, got $other")
  }

  private def rows(e: Env): IO[(Long, Long, Long)] =
    (
      e.n("SELECT count(*) FROM thread"),
      e.n("SELECT count(*) FROM anchor_version"),
      e.n("SELECT count(*) FROM comment")
    ).tupled

  dbTest("Created: one thread, one original current visible anchor, one comment, derived columns set") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org", "Ann")
      (u, _) = us
      body = "  Is this\n exon   real?  "
      req = newThread(body = body, start = 100, end = 200)
      r <- e.comments.createThread(u.id, req)
      d = created(r)
      thread <- sql"""SELECT created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id
                      FROM thread WHERE id = ${req.id.value}"""
        .query[(Long, Instant, Instant, String, Int, Option[String], Option[Long])]
        .unique
        .transact(xa)
      anchor <- sql"""SELECT method, is_current, thread_visible, lower(span), upper(span), s.name, asm.accession
                      FROM anchor_version a JOIN sequence s ON s.id = a.sequence_id JOIN assembly asm ON asm.id = a.assembly_id
                      WHERE a.thread_id = ${req.id.value}"""
        .query[(String, Boolean, Boolean, Long, Long, String, String)]
        .to[List]
        .transact(xa)
      stored <- sql"SELECT body, author_id, status, created_at FROM comment WHERE thread_id = ${req.id.value}"
        .query[(String, Long, String, Instant)]
        .to[List]
        .transact(xa)
      counts <- rows(e)
      inv <- e.invariants
    } yield {
      assertEquals(counts, (1L, 1L, 1L))
      assertEquals(thread, (u.id.value, t0, t0, "visible", 1, Some("Is this exon real?"), Some(u.id.value)))
      assertEquals(Some(Preview.of(req.body)), thread._6)
      assertEquals(anchor, List(("original", true, true, 100L, 200L, Seq1, Asm)))
      assertEquals(stored, List((body, u.id.value, "visible", t0))) // exact text, whitespace kept
      assertEquals(d.id, req.id)
      assertEquals(d.span, Span.from(100, 200).toOption.get)
      assertEquals(d.commentCount, 1)
      assertEquals((d.createdAt, d.lastActivityAt), (t0, t0))
      assertEquals(d.featureContext, None)
      assertEquals(
        d.comments.map(c => (c.status, c.body.map(_.value), c.mine)),
        List((CommentStatus.Visible, Some(body), true))
      )
      assertEquals(d.comments.head.author, Some(Author.Named(u.displayName)))
      assertEquals(inv, Nil)
    }
  }

  dbTest("an alias resolves to the canonical sequence, stored and returned as the FASTA name") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      byAlias <- e.comments.createThread(u.id, newThread(sequence = "chr1"))
      byOther <- e.comments.createThread(u.id, newThread(sequence = "CM900001.1"))
      names <- e.n(
        s"SELECT count(*) FROM anchor_version a JOIN sequence s ON s.id = a.sequence_id WHERE s.name = '$Seq1'"
      )
    } yield {
      assertEquals(created(byAlias).sequence.value, Seq1)
      assertEquals(created(byOther).sequence.value, Seq1)
      assertEquals(names, 2L)
    }
  }

  dbTest("feature context is stored in the four columns and the label is stripped") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      req = newThread(feature = Some((Set1, "exon-XM_1-3", "exon", "  exon 3 of XM_1  ")))
      d <- e.comments.createThread(u.id, req).map(created)
      cols <- sql"""SELECT aset.slug, t.feature_id, t.feature_type, t.feature_label
                    FROM thread t JOIN annotation_set aset ON aset.id = t.feature_set_id WHERE t.id = ${req.id.value}"""
        .query[(String, String, String, String)]
        .unique
        .transact(xa)
    } yield {
      assertEquals(cols, (Set1, "exon-XM_1-3", "exon", "exon 3 of XM_1"))
      assertEquals(d.featureContext, req.featureContext)
    }
  }

  dbTest("single-base and last-base spans are accepted") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      first <- e.comments.createThread(u.id, newThread(start = 0, end = 1))
      last <- e.comments.createThread(u.id, newThread(start = 4999, end = 5000))
    } yield {
      assertEquals(created(first).span, Span.from(0, 1).toOption.get)
      assertEquals(created(last).span, Span.from(4999, 5000).toOption.get)
    }
  }

  private val invalidCases: List[(String, NewThread, String)] = List(
    ("end beyond sequence", newThread(start = 0, end = 5001), "end 5001 is beyond the sequence length 5000"),
    (
      "alias sequence end beyond",
      newThread(sequence = "chr2", start = 0, end = 3001),
      "end 3001 is beyond the sequence length 3000"
    ),
    ("negative start", newThread(start = -1, end = 10), "start must be >= 0, got -1"),
    ("empty span", newThread(start = 10, end = 10), "start must be less than end, got start=10 end=10"),
    ("inverted span", newThread(start = 20, end = 10), "start must be less than end, got start=20 end=10"),
    ("unknown assembly", newThread(assembly = "GCF_000000009.1"), "No assembly with accession GCF_000000009.1"),
    ("unknown sequence", newThread(sequence = "nope"), "No sequence named nope on this assembly"),
    (
      "unknown annotation set",
      newThread(feature = Some(("nope", "f", "exon", "label"))),
      "No annotation set nope on this assembly"
    ),
    (
      "annotation set of another assembly",
      newThread(feature = Some((OtherSet, "f", "exon", "label"))),
      s"No annotation set $OtherSet on this assembly"
    )
  )

  invalidCases.foreach { case (name, req, message) =>
    dbTest(s"Invalid, nothing written: $name") { xa =>
      for {
        e <- env(xa)
        us <- e.user("ann@example.org")
        (u, _) = us
        r <- e.comments.createThread(u.id, req)
        counts <- rows(e)
      } yield {
        assertEquals(r, CreateThreadResult.Invalid(message))
        assertEquals(counts, (0L, 0L, 0L))
      }
    }
  }

  dbTest("replay: Created then Replayed, no new rows, and the replay shows the current thread") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      bs <- e.user("bob@example.org", "Bob")
      req = newThread()
      first <- e.comments.createThread(u.id, req)
      same <- e.comments.createThread(u.id, req)
      _ <- e.clock.advance(java.time.Duration.ofMinutes(5))
      _ <- e.addComment(req.id, bs._1.id, "a reply")
      again <- e.comments.createThread(u.id, req)
      counts <- rows(e)
      inv <- e.invariants
    } yield {
      assertEquals(same, CreateThreadResult.Replayed(created(first)))
      val d = again match {
        case CreateThreadResult.Replayed(d) => d
        case other                          => fail(s"$other")
      }
      assertEquals(d.commentCount, 2)
      assertEquals(d.comments.map(_.body.map(_.value)), List(Some(req.body.value), Some("a reply")))
      assertEquals(d.comments.map(_.mine), List(true, false))
      assertEquals(counts, (1L, 1L, 2L))
      assertEquals(inv, Nil)
    }
  }

  // G-DB3: an opener deleted by its author, while a visible reply keeps the thread visible, still replays.
  for (editFirst <- List(false, true))
    dbTest(s"replay after the opener was ${if (editFirst) "edited and then " else ""}deleted by its author") { xa =>
      for {
        e <- env(xa)
        ann <- e.user("ann@example.org", "Ann")
        bob <- e.user("bob@example.org", "Bob")
        req = newThread(body = "original opener")
        opening <- e.comments.createThread(ann._1.id, req).map(created).map(_.comments.head.id)
        _ <- e.addComment(req.id, bob._1.id, "a visible reply")
        _ <-
          if (editFirst)
            e.comments
              .editComment(
                ann._1.id,
                opening,
                CommentEdit.from("edited opener", 1).fold(es => fail(es.toString), identity)
              )
              .void
          else IO.unit
        _ <- e.comments.deleteComment(ann._1.id, opening)
        before <- rows(e)
        threadBefore <- sql"SELECT status, comment_count, preview FROM thread WHERE id = ${req.id.value}"
          .query[(String, Int, Option[String])]
          .unique
          .transact(xa)
        replay <- e.comments.createThread(ann._1.id, req)
        newText <- e.comments.createThread(ann._1.id, newThread(id = req.id.value, body = "edited opener"))
        after <- rows(e)
        inv <- e.invariants
      } yield {
        assertEquals(threadBefore, ("visible", 1, Some("a visible reply")))
        replay match {
          case CreateThreadResult.Replayed(d) =>
            assertEquals(d.comments.map(_.status), List(CommentStatus.Deleted, CommentStatus.Visible))
            assertEquals(d.comments.head.body, None)
            assertEquals(d.comments.map(_.body.map(_.value)).last, Some("a visible reply"))
          case other => fail(s"expected Replayed, got $other")
        }
        assertEquals(newText, CreateThreadResult.Conflict)
        assertEquals(before, after)
        assertEquals(inv, Nil)
      }
    }

  // Each variant of the origin, with the expected outcome of replaying the base request with that variant.
  private def replayed(r: CreateThreadResult) = r.isInstanceOf[CreateThreadResult.Replayed]

  dbTest("same body: only the exact origin replays") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      bob <- e.user("bob@example.org", "Bob")
      id = UUID.randomUUID()
      base = newThread(id = id, body = "Hello  world \n", start = 100, end = 200)
      _ <- e.comments.createThread(u.id, base).map(created)
      variants = List[(String, UserId, NewThread, Boolean)](
        ("identical", u.id, base, true),
        (
          "alias instead of canonical name",
          u.id,
          newThread(id = id, sequence = "chr1", body = "Hello  world \n"),
          true
        ),
        ("another assembly", u.id, newThread(id = id, assembly = Asm2, body = "Hello  world \n"), false),
        ("another sequence", u.id, newThread(id = id, sequence = Seq2, body = "Hello  world \n"), false),
        ("start", u.id, newThread(id = id, start = 101, body = "Hello  world \n"), false),
        ("end", u.id, newThread(id = id, end = 201, body = "Hello  world \n"), false),
        ("body trailing whitespace dropped", u.id, newThread(id = id, body = "Hello  world"), false),
        ("body whitespace collapsed", u.id, newThread(id = id, body = "Hello world \n"), false),
        ("body case", u.id, newThread(id = id, body = "hello  world \n"), false),
        ("body extra char", u.id, newThread(id = id, body = "Hello  world \n."), false),
        ("feature added", u.id, newThread(id = id, body = "Hello  world \n", feature = Some(Feature)), false),
        ("another author", bob._1.id, base, false)
      )
      results <- variants.traverse { case (name, who, req, expectReplay) =>
        e.comments.createThread(who, req).map(r => (name, r, expectReplay))
      }
      counts <- rows(e)
    } yield {
      results.foreach { case (name, r, expectReplay) =>
        if (expectReplay) assert(replayed(r), s"$name: expected Replayed, got $r")
        else assertEquals(r, CreateThreadResult.Conflict, name)
      }
      assertEquals(counts, (1L, 1L, 1L))
    }
  }

  dbTest("same body with a feature context: each feature field matters, label whitespace does not") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, _) = us
      id = UUID.randomUUID()
      f = Feature
      base = newThread(id = id, feature = Some(f))
      _ <- e.comments.createThread(u.id, base).map(created)
      variants = List[(String, Option[(String, String, String, String)], Boolean)](
        ("identical", Some(f), true),
        ("padded label", Some(f.copy(_4 = "  " + f._4 + "\t")), true),
        ("label", Some(f.copy(_4 = f._4 + "!")), false),
        ("feature id", Some(f.copy(_2 = "exon-XM_1-4")), false),
        ("feature type", Some(f.copy(_3 = "CDS")), false),
        ("annotation set", Some(f.copy(_1 = OtherSet)), false),
        ("feature removed", None, false)
      )
      results <- variants.traverse { case (name, feature, expectReplay) =>
        e.comments.createThread(u.id, newThread(id = id, feature = feature)).map(r => (name, r, expectReplay))
      }
    } yield results.foreach { case (name, r, expectReplay) =>
      // OtherSet is not on the first assembly: that is Invalid, which is still not a replay.
      if (name == "annotation set") assert(r.isInstanceOf[CreateThreadResult.Invalid], s"$name: $r")
      else if (expectReplay) assert(replayed(r), s"$name: expected Replayed, got $r")
      else assertEquals(r, CreateThreadResult.Conflict, name)
    }
  }

  dbTest("composed and decomposed unicode bodies are different") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      id = UUID.randomUUID()
      _ <- e.comments.createThread(us._1.id, newThread(id = id, body = "café"))
      r <- e.comments.createThread(us._1.id, newThread(id = id, body = "café"))
    } yield assertEquals(r, CreateThreadResult.Conflict)
  }

  for (status <- List("hidden", "deleted"))
    dbTest(s"a $status thread is Gone whatever the body or author, and Gone wins over Conflict") { xa =>
      for {
        e <- env(xa)
        us <- e.user("ann@example.org")
        (u, _) = us
        bob <- e.user("bob@example.org", "Bob")
        req = newThread()
        opening <- e.comments.createThread(u.id, req).map(created).map(_.comments.head.id)
        _ <- e.setStatus(opening, status)
        status_ <- sql"SELECT status FROM thread WHERE id = ${req.id.value}".query[String].unique.transact(xa)
        same <- e.comments.createThread(u.id, req)
        otherBody <- e.comments.createThread(u.id, newThread(id = req.id.value, body = "different"))
        otherAuthor <- e.comments.createThread(bob._1.id, req)
        otherEverything <- e.comments.createThread(
          bob._1.id,
          newThread(id = req.id.value, start = 1, end = 2, body = "x")
        )
        counts <- rows(e)
        inv <- e.invariants
      } yield {
        assertEquals(status_, status)
        List(same, otherBody, otherAuthor, otherEverything).foreach(assertEquals(_, CreateThreadResult.Gone))
        assertEquals(counts, (1L, 1L, 1L))
        assertEquals(inv, Nil)
      }
    }

  dbTest("NotSignedIn for a deleted and for an unknown user, nothing written") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      (u, s) = us
      existing = newThread()
      _ <- e.comments.createThread(u.id, existing)
      gone <- e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw)
      afterDelete <- e.comments.createThread(u.id, newThread())
      replayAfterDelete <- e.comments.createThread(u.id, existing)
      unknown <- e.comments.createThread(UserId(987654321L), newThread())
      counts <- rows(e)
    } yield {
      assertEquals(gone, DeleteAccountResult.Deleted)
      assertEquals(afterDelete, CreateThreadResult.NotSignedIn)
      assertEquals(replayAfterDelete, CreateThreadResult.NotSignedIn)
      assertEquals(unknown, CreateThreadResult.NotSignedIn)
      assertEquals(counts, (1L, 1L, 1L))
    }
  }

  dbTest("two users create different threads on the same span without interference") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      bob <- e.user("bob@example.org", "Bob")
      a <- e.comments.createThread(us._1.id, newThread()).map(created)
      b <- e.comments.createThread(bob._1.id, newThread()).map(created)
      inv <- e.invariants
    } yield {
      assertEquals(a.comments.head.mine && b.comments.head.mine, true)
      assertEquals(b.comments.head.author, Some(Author.Named(bob._1.displayName)))
      assertEquals(inv, Nil)
    }
  }
}
