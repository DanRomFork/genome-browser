package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.annotation.{AnnotationIndexes, IndexLookup}
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.domain.catalog.{Accession, AnnotationSetId}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.DatabaseSuite

import java.util.UUID
import scala.concurrent.duration.*

/** B6.4: the server checks the feature claim against the annotation, computes the label and stores both. */
class FeatureContextSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val Chr1 = "NC_000001.1"
  private val Chr2 = "NC_000002.1"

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

  private def claim(id: String, part: String): Option[(String, String, String)] = Some((Set1, id, part))

  // (transcript or gene id, part, sequence, start, end, expected label). The strand of each is in the name.
  private val golden: List[(String, String, String, String, Long, Long, String)] = List(
    ("gene on +", "gene-LOC900001", "gene", Chr1, 200, 1400, "gene orxA"),
    ("gene on -", "gene-LOC900002", "gene", Chr1, 1100, 2300, "gene orxB"),
    ("transcript on +", "rna-XM_900001.1", "transcript", Chr1, 200, 1400, "transcript XM_900001.1 (gene orxA)"),
    ("transcript on -", "rna-XM_900003.1", "transcript", Chr1, 1100, 2300, "transcript XM_900003.1 (gene orxB)"),
    ("exon 2 on +", "rna-XM_900001.1", "exon", Chr1, 600, 800, "exon 2 of transcript XM_900001.1 (gene orxA)"),
    (
      "exon 1 on - is the rightmost",
      "rna-XM_900003.1",
      "exon",
      Chr1,
      2100,
      2300,
      "exon 1 of transcript XM_900003.1 (gene orxB)"
    ),
    (
      "exon 3 on - is the leftmost",
      "rna-XM_900003.1",
      "exon",
      Chr1,
      1100,
      1300,
      "exon 3 of transcript XM_900003.1 (gene orxB)"
    ),
    ("intron 1 on +", "rna-XM_900001.1", "intron", Chr1, 400, 600, "intron 1 of transcript XM_900001.1 (gene orxA)"),
    ("intron 1 on -", "rna-XM_900003.1", "intron", Chr1, 1800, 2100, "intron 1 of transcript XM_900003.1 (gene orxB)"),
    ("intron 2 on -", "rna-XM_900003.1", "intron", Chr1, 1300, 1600, "intron 2 of transcript XM_900003.1 (gene orxB)"),
    ("single exon", "rna-XM_900004.1", "exon", Chr1, 3000, 3600, "exon 1 of transcript XM_900004.1 (gene orxC)"),
    ("last base of chr2", "rna-XM_900005.1", "exon", Chr2, 2800, 3000, "exon 2 of transcript XM_900005.1 (gene orxD)")
  )

  golden.foreach { case (name, id, part, seq, start, end, label) =>
    dbTest(s"Created with the computed label: $name") { xa =>
      for {
        e <- env(xa)
        us <- e.user("ann@example.org")
        req = newThread(sequence = seq, start = start, end = end, feature = claim(id, part))
        d <- e.comments.createThread(us._1.id, req).map(created)
        cols <- sql"""SELECT aset.slug, t.feature_id, t.feature_part, t.feature_label
                      FROM thread t JOIN annotation_set aset ON aset.id = t.feature_set_id
                      WHERE t.id = ${req.id.value}"""
          .query[(String, String, String, String)]
          .unique
          .transact(xa)
        inv <- e.invariants
      } yield {
        assertEquals(cols, (Set1, id, part, label))
        assertEquals(d.featureContext.map(_.label), Some(label))
        assertEquals(d.featureContext.map(_.claim.part.value), Some(part))
        assertEquals(inv, Nil)
      }
    }
  }

  dbTest("an alias sequence name resolves and matches the annotation's canonical name") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(
        us._1.id,
        newThread(sequence = "chr1", start = 600, end = 800, feature = Some(Feature))
      )
    } yield assertEquals(created(r).featureContext.map(_.label), Some(Exon2Label))
  }

  dbTest("a thread without a feature context stores four nulls") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      req = newThread()
      d <- e.comments.createThread(us._1.id, req).map(created)
      n <- e.n(
        "SELECT count(*) FROM thread WHERE feature_set_id IS NULL AND feature_id IS NULL AND feature_part IS NULL AND feature_label IS NULL"
      )
    } yield {
      assertEquals(d.featureContext, None)
      assertEquals(n, 1L)
    }
  }

  private val mismatches: List[(String, NewThread, String)] = List(
    (
      "feature not found",
      newThread(sequence = Chr1, start = 200, end = 1400, feature = claim("rna-XM_1.1", "transcript")),
      "No feature rna-XM_1.1 in annotation set ncbi-refseq-test1"
    ),
    (
      "span off by one at the end",
      newThread(start = 600, end = 801, feature = claim("rna-XM_900001.1", "exon")),
      "No exon of rna-XM_900001.1 has start=600 end=801"
    ),
    (
      "span off by one at the start",
      newThread(start = 599, end = 800, feature = claim("rna-XM_900001.1", "exon")),
      "No exon of rna-XM_900001.1 has start=599 end=800"
    ),
    (
      "gene span off by one",
      newThread(start = 200, end = 1399, feature = claim("gene-LOC900001", "gene")),
      "Gene gene-LOC900001 spans start=200 end=1400, not start=200 end=1399"
    ),
    (
      "other sequence",
      newThread(sequence = Chr1, start = 2000, end = 3000, feature = claim("rna-XM_900005.1", "exon")),
      "Feature rna-XM_900005.1 is on NC_000002.1, not NC_000001.1"
    ),
    (
      "intron of a single-exon transcript",
      newThread(start = 3000, end = 3600, feature = claim("rna-XM_900004.1", "intron")),
      "rna-XM_900004.1 has no intron with start=3000 end=3600"
    ),
    (
      "gene id with part transcript",
      newThread(start = 200, end = 1400, feature = claim("gene-LOC900001", "transcript")),
      "Feature gene-LOC900001 has no exons, so it is not a transcript"
    ),
    (
      "transcript id with part gene",
      newThread(start = 200, end = 1400, feature = claim("rna-XM_900001.1", "gene")),
      "Feature rna-XM_900001.1 is not a top-level feature, so it is not a gene"
    ),
    (
      "an exon feature id is not a feature",
      newThread(start = 200, end = 400, feature = claim("exon-XM_900001.1-1", "exon")),
      s"No feature exon-XM_900001.1-1 in annotation set $Set1"
    )
  )

  mismatches.foreach { case (name, req, message) =>
    dbTest(s"Invalid with the specific message, nothing written: $name") { xa =>
      for {
        e <- env(xa)
        us <- e.user("ann@example.org")
        r <- e.comments.createThread(us._1.id, req)
        counts <- rows(e)
      } yield {
        assertEquals(r, CreateThreadResult.Invalid(message))
        assertEquals(counts, (0L, 0L, 0L))
      }
    }
  }

  dbTest("a registered set whose index is not served is AnnotationUnavailable, nothing written") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(
        us._1.id,
        newThread(assembly = Asm2, start = 600, end = 800, feature = Some((OtherSet, "rna-XM_900001.1", "exon")))
      )
      counts <- rows(e)
    } yield {
      // The set is registered on Asm2, but the fixed map has no index for it, so the claim cannot be checked.
      assert(r.isInstanceOf[CreateThreadResult.AnnotationUnavailable], r.toString)
      assertEquals(counts, (0L, 0L, 0L))
    }
  }

  dbTest("a set registered on another assembly is Invalid whatever the index") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(
        us._1.id,
        newThread(assembly = Asm, start = 600, end = 800, feature = Some((OtherSet, "rna-XM_900001.1", "exon")))
      )
    } yield assertEquals(r, CreateThreadResult.Invalid(s"No annotation set $OtherSet on this assembly"))
  }

  dbTest("a feature of Set1 claimed on Asm2, where only other-set is registered, is Invalid (wrong set)") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(
        us._1.id,
        newThread(assembly = Asm2, start = 600, end = 800, feature = Some((Set1, "rna-XM_900001.1", "exon")))
      )
      counts <- rows(e)
    } yield {
      assertEquals(r, CreateThreadResult.Invalid(s"No annotation set $Set1 on this assembly"))
      assertEquals(counts, (0L, 0L, 0L))
    }
  }

  dbTest("AnnotationUnavailable when the set's index is not available, nothing written") { xa =>
    for {
      e <- env(xa, AnnotationIndexes.fixed[IO](Map.empty))
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(start = 600, end = 800, feature = Some(Feature)))
      noFeature <- e.comments.createThread(us._1.id, newThread())
      counts <- rows(e)
    } yield {
      assert(r.isInstanceOf[CreateThreadResult.AnnotationUnavailable], r.toString)
      assert(noFeature.isInstanceOf[CreateThreadResult.Created], noFeature.toString)
      assertEquals(counts, (1L, 1L, 1L))
    }
  }

  dbTest("an unregistered set is Invalid even when the index is unavailable") { xa =>
    for {
      e <- env(xa, AnnotationIndexes.fixed[IO](Map.empty))
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(feature = Some(("nope", "f", "exon"))))
    } yield assertEquals(r, CreateThreadResult.Invalid("No annotation set nope on this assembly"))
  }

  // ---- replay and conflict ----

  private val gene = claim("gene-LOC900001", "gene")
  private val transcript1 = claim("rna-XM_900001.1", "transcript")
  private val transcript2 = claim("rna-XM_900002.1", "transcript")
  private def wide(id: UUID, f: Option[(String, String, String)]) =
    newThread(id = id, start = 200, end = 1400, feature = f)

  dbTest("replay compares set, feature id and part: gene vs transcript vs another transcript conflict") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      id = UUID.randomUUID()
      first <- e.comments.createThread(us._1.id, wide(id, gene))
      same <- e.comments.createThread(us._1.id, wide(id, gene))
      asTranscript <- e.comments.createThread(us._1.id, wide(id, transcript1))
      other <- e.comments.createThread(us._1.id, wide(id, transcript2))
      none <- e.comments.createThread(us._1.id, wide(id, None))
      counts <- rows(e)
    } yield {
      assertEquals(same, CreateThreadResult.Replayed(created(first)))
      assertEquals(asTranscript, CreateThreadResult.Conflict)
      assertEquals(other, CreateThreadResult.Conflict)
      assertEquals(none, CreateThreadResult.Conflict)
      assertEquals(counts, (1L, 1L, 1L))
    }
  }

  dbTest("a thread without a feature, repeated with one on the same span, is a conflict") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      id = UUID.randomUUID()
      _ <- e.comments.createThread(us._1.id, newThread(id = id, start = 600, end = 800))
      r <- e.comments.createThread(us._1.id, newThread(id = id, start = 600, end = 800, feature = Some(Feature)))
    } yield assertEquals(r, CreateThreadResult.Conflict)
  }

  dbTest("replay of an intron claim and of a minus-strand exon claim") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      a = newThread(start = 1800, end = 2100, feature = claim("rna-XM_900003.1", "intron"))
      b = newThread(start = 2100, end = 2300, feature = claim("rna-XM_900003.1", "exon"))
      _ <- List(a, b).traverse(e.comments.createThread(us._1.id, _))
      ra <- e.comments.createThread(us._1.id, a)
      rb <- e.comments.createThread(us._1.id, b)
    } yield {
      assert(ra.isInstanceOf[CreateThreadResult.Replayed], ra.toString)
      assert(rb.isInstanceOf[CreateThreadResult.Replayed], rb.toString)
    }
  }

  dbTest("a replay ignores the stored label: it still replays after the label was changed in SQL") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      req = newThread(start = 600, end = 800, feature = Some(Feature))
      _ <- e.comments.createThread(us._1.id, req)
      _ <- e.exec(s"UPDATE thread SET feature_label = 'older wording' WHERE id = '${req.id.value}'")
      r <- e.comments.createThread(us._1.id, req)
    } yield r match {
      case CreateThreadResult.Replayed(d) => assertEquals(d.featureContext.map(_.label), Some("older wording"))
      case other                          => fail(s"expected Replayed, got $other")
    }
  }

  // ---- precedence (design 1.2) ----

  for (status <- List("hidden", "deleted"))
    dbTest(s"precedence: an invalid claim on a $status thread's id is Invalid, a valid one is Gone") { xa =>
      for {
        e <- env(xa)
        us <- e.user("ann@example.org")
        req = newThread(start = 600, end = 800, feature = Some(Feature))
        opening <- e.comments.createThread(us._1.id, req).map(created).map(_.comments.head.id)
        _ <- e.setStatus(opening, status)
        valid <- e.comments.createThread(us._1.id, req)
        invalid <- e.comments.createThread(
          us._1.id,
          newThread(id = req.id.value, start = 600, end = 801, feature = Some(Feature))
        )
      } yield {
        assertEquals(valid, CreateThreadResult.Gone)
        assert(invalid.isInstanceOf[CreateThreadResult.Invalid], invalid.toString)
      }
    }

  dbTest("precedence: an invalid claim on a taken id is Invalid, not Conflict") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      id = UUID.randomUUID()
      _ <- e.comments.createThread(us._1.id, newThread(id = id, start = 600, end = 800, feature = Some(Feature)))
      r <- e.comments.createThread(
        us._1.id,
        newThread(id = id, start = 600, end = 800, feature = claim("nope", "exon"))
      )
    } yield assert(r.isInstanceOf[CreateThreadResult.Invalid], r.toString)
  }

  dbTest("precedence: an unavailable index gives AnnotationUnavailable even for a replay") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      req = newThread(start = 600, end = 800, feature = Some(Feature))
      _ <- e.comments.createThread(us._1.id, req)
      down <- env(xa, AnnotationIndexes.fixed[IO](Map.empty)).map(_.comments)
      r <- down.createThread(us._1.id, req)
    } yield assert(r.isInstanceOf[CreateThreadResult.AnnotationUnavailable], r.toString)
  }

  dbTest("a span error is reported before the feature is looked at") { xa =>
    for {
      e <- env(xa)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(start = 0, end = 99999, feature = claim("nope", "gene")))
    } yield assertEquals(r, CreateThreadResult.Invalid("end 99999 is beyond the sequence length 5000"))
  }

  // ---- the loader is only called for a registered assembly and set ----

  private def counting: IO[(AnnotationIndexes[IO], IO[Int])] =
    IO.ref(0).map { calls =>
      val real = tinyIndexes
      val stub = new AnnotationIndexes[IO] {
        override def lookup(assembly: Accession, set: AnnotationSetId): IO[IndexLookup] =
          calls.update(_ + 1) *> real.lookup(assembly, set)
      }
      (stub, calls.get)
    }

  dbTest("the loader is not called for an unregistered set; the 400 is unchanged") { xa =>
    for {
      c <- counting
      (stub, calls) = c
      e <- env(xa, stub)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(feature = Some(("nope", "f", "exon"))))
      n <- calls
    } yield {
      assertEquals(r, CreateThreadResult.Invalid("No annotation set nope on this assembly"))
      assertEquals(n, 0)
    }
  }

  dbTest("the loader is not called for an unknown assembly; the 400 is unchanged") { xa =>
    for {
      c <- counting
      (stub, calls) = c
      e <- env(xa, stub)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(
        us._1.id,
        newThread(assembly = "GCF_000000009.1", feature = Some(Feature))
      )
      n <- calls
    } yield {
      assertEquals(r, CreateThreadResult.Invalid("No assembly with accession GCF_000000009.1"))
      assertEquals(n, 0)
    }
  }

  dbTest("the loader is not called for a set registered on another assembly") { xa =>
    for {
      c <- counting
      (stub, calls) = c
      e <- env(xa, stub)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(feature = Some((OtherSet, "f", "exon"))))
      n <- calls
    } yield {
      assertEquals(r, CreateThreadResult.Invalid(s"No annotation set $OtherSet on this assembly"))
      assertEquals(n, 0)
    }
  }

  dbTest("the loader is called once for a registered set") { xa =>
    for {
      c <- counting
      (stub, calls) = c
      e <- env(xa, stub)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread(start = FeatureStart, end = FeatureEnd, feature = Some(Feature)))
      n <- calls
    } yield {
      assertEquals(created(r).featureContext.map(_.label), Some(Exon2Label))
      assertEquals(n, 1)
    }
  }

  dbTest("the loader is never called for a thread without a feature context") { xa =>
    for {
      c <- counting
      (stub, calls) = c
      e <- env(xa, stub)
      us <- e.user("ann@example.org")
      r <- e.comments.createThread(us._1.id, newThread())
      n <- calls
    } yield {
      assert(r.isInstanceOf[CreateThreadResult.Created], r.toString)
      assertEquals(n, 0)
    }
  }
}
