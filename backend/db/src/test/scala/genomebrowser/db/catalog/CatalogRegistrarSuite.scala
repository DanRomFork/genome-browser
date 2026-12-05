package genomebrowser.db.catalog

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import genomebrowser.db.catalog.CatalogTestSupport.*
import genomebrowser.testkit.DatabaseSuite

class CatalogRegistrarSuite extends DatabaseSuite {
  import RegistrationResult.*

  private def registrar(xa: Transactor[IO]) = CatalogRegistrar.database[IO](xa)

  test("sanity: starts empty") {
    database().rollback(counts).map(c => assertEquals(c, Counts(0, 0, 0, 0)))
  }

  dbTest("registering the tiny fixture creates everything and the set is the default") { xa =>
    for {
      r <- registrar(xa).register(tiny)
      c <- counts(xa)
    } yield {
      assertEquals(r, Registered(newAssembly = true, isDefault = true, sequenceCount = 3))
      assertEquals(c, Counts(1, 1, 3, 1))
    }
  }

  dbTest("re-registering the same data is AlreadyRegistered and writes nothing") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      before <- counts(xa)
      again <- registrar(xa).register(tiny)
      after <- counts(xa)
    } yield {
      assertEquals(again, AlreadyRegistered)
      assertEquals(after, before)
    }
  }

  dbTest("a second release is registered for the existing assembly and is not the default") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      r <- registrar(xa).register(variant(setId = "ncbi-refseq-test2", release = "TEST2"))
      c <- counts(xa)
      defaults <- sql"SELECT slug FROM annotation_set WHERE is_default".query[String].to[List].transact(xa)
    } yield {
      assertEquals(r, Registered(newAssembly = false, isDefault = false, sequenceCount = 3))
      assertEquals(c, Counts(1, 1, 3, 2))
      assertEquals(defaults, List("ncbi-refseq-test1"))
    }
  }

  dbTest("a third release is also not the default") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      _ <- registrar(xa).register(variant(setId = "r2", release = "R2"))
      r <- registrar(xa).register(variant(setId = "r3", release = "R3"))
    } yield assertEquals(r, Registered(newAssembly = false, isDefault = false, sequenceCount = 3))
  }

  private def assertConflict(
      xa: Transactor[IO],
      seed: IO[Any],
      attempt: genomebrowser.domain.catalog.AssemblyRegistration
  )(
      expected: RegistrationConflict
  ): IO[Unit] =
    for {
      _ <- seed
      before <- counts(xa)
      r <- registrar(xa).register(attempt)
      after <- counts(xa)
    } yield {
      assertEquals(r, Conflict(expected))
      assertEquals(after, before)
    }

  dbTest("conflict: same taxon, different scientific name (new assembly)") { xa =>
    assertConflict(
      xa,
      registrar(xa).register(tiny),
      variant(accession = "GCF_000000002.1", organismName = "Other name")
    )(
      RegistrationConflict.OrganismMismatch(900000, "Spikeus testensis", "Other name")
    )
  }

  dbTest("conflict: existing assembly with a different organism name") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(organismName = "Other name", setId = "x", release = "X"))(
      RegistrationConflict.OrganismMismatch(900000, "Spikeus testensis", "Other name")
    )
  }

  dbTest("conflict: existing assembly with a different taxon") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(taxonId = 5, setId = "x", release = "X"))(
      RegistrationConflict.TaxonMismatch("GCF_000000001.1", 900000, 5)
    ).map(_ => ())
  }

  test("TaxonMismatch message names the accession and both taxon ids") {
    val m = RegistrationConflict.TaxonMismatch("GCF_000000001.1", 900000, 5).message
    assert(m.contains("GCF_000000001.1"), m)
    assert(m.contains("900000"), m)
    assert(m.contains("5"), m)
  }

  dbTest("taxon mismatch result message names both taxon ids") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      r <- registrar(xa).register(variant(taxonId = 5, setId = "x", release = "X"))
    } yield r match {
      case Conflict(c: RegistrationConflict.TaxonMismatch) =>
        assertEquals(c, RegistrationConflict.TaxonMismatch("GCF_000000001.1", 900000, 5))
        assert(c.message.contains("900000") && c.message.contains("5"), c.message)
      case other => fail(s"expected TaxonMismatch, got $other")
    }
  }

  dbTest("conflict: assembly name differs") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(name = "renamed", setId = "x", release = "X"))(
      RegistrationConflict.AssemblyMismatch("GCF_000000001.1", "name")
    )
  }

  dbTest("conflict: assembly source differs") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(source = "GenBank", setId = "x", release = "X"))(
      RegistrationConflict.AssemblyMismatch("GCF_000000001.1", "source")
    )
  }

  dbTest("conflict: a sequence length differs") { xa =>
    val changed = tiny.sequences.updated(0, tiny.sequences.head.copy(length = 4999))
    assertConflict(xa, registrar(xa).register(tiny), variant(sequences = changed, setId = "x", release = "X"))(
      RegistrationConflict.SequencesMismatch("GCF_000000001.1")
    )
  }

  dbTest("conflict: sequences in a different order") { xa =>
    assertConflict(
      xa,
      registrar(xa).register(tiny),
      variant(sequences = tiny.sequences.reverse, setId = "x", release = "X")
    )(
      RegistrationConflict.SequencesMismatch("GCF_000000001.1")
    )
  }

  dbTest("conflict: an alias differs") { xa =>
    val changed = tiny.sequences.updated(0, tiny.sequences.head.copy(aliases = tiny.sequences.head.aliases.drop(1)))
    assertConflict(xa, registrar(xa).register(tiny), variant(sequences = changed, setId = "x", release = "X"))(
      RegistrationConflict.SequencesMismatch("GCF_000000001.1")
    )
  }

  dbTest("conflict: a sequence is missing") { xa =>
    assertConflict(
      xa,
      registrar(xa).register(tiny),
      variant(sequences = tiny.sequences.take(2), setId = "x", release = "X")
    )(
      RegistrationConflict.SequencesMismatch("GCF_000000001.1")
    )
  }

  dbTest("conflict: same set id with a different release") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(release = "TEST9"))(
      RegistrationConflict.AnnotationSetMismatch("GCF_000000001.1", "ncbi-refseq-test1")
    )
  }

  dbTest("conflict: same set id with a different source") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(setSource = "Ensembl"))(
      RegistrationConflict.AnnotationSetMismatch("GCF_000000001.1", "ncbi-refseq-test1")
    )
  }

  dbTest("conflict: same source and release under another set id") { xa =>
    assertConflict(xa, registrar(xa).register(tiny), variant(setId = "other-slug"))(
      RegistrationConflict.DuplicateRelease("GCF_000000001.1", "NCBI RefSeq", "TEST1", "ncbi-refseq-test1")
    )
  }

  dbTest("a conflict on a new assembly does not leave the organism behind") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      before <- counts(xa)
      r <- registrar(xa).register(variant(accession = "GCF_000000002.1", taxonId = 900000, organismName = "Bad"))
      after <- counts(xa)
    } yield {
      assertEquals(
        r,
        Conflict(RegistrationConflict.OrganismMismatch(900000, "Spikeus testensis", "Bad"))
      )
      assertEquals(after, before)
    }
  }

  dbTest("the registrar is usable after a conflict") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      _ <- registrar(xa).register(variant(name = "renamed"))
      r <- registrar(xa).register(variant(setId = "r2", release = "R2"))
    } yield assertEquals(r, Registered(newAssembly = false, isDefault = false, sequenceCount = 3))
  }

  dbTest("two assemblies with the same taxon share one organism row") { xa =>
    for {
      a <- registrar(xa).register(tiny)
      b <- registrar(xa).register(variant(accession = "GCF_000000002.1", name = "spike2"))
      c <- counts(xa)
    } yield {
      assertEquals(a, Registered(newAssembly = true, isDefault = true, sequenceCount = 3))
      assertEquals(b, Registered(newAssembly = true, isDefault = true, sequenceCount = 3))
      assertEquals(c, Counts(1, 2, 6, 2))
    }
  }

  dbTest("each assembly gets its own default set") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      _ <- registrar(xa).register(variant(accession = "GCF_000000002.1"))
      n <- sql"SELECT count(*) FROM annotation_set WHERE is_default".query[Int].unique.transact(xa)
    } yield assertEquals(n, 2)
  }

  dbTest("a second default inserted directly violates the unique index (23505)") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      id <- sql"SELECT id FROM assembly".query[Long].unique.transact(xa)
      res <- CatalogSql.insertAnnotationSet(id, "second", "NCBI RefSeq", "TEST2", true).run.transact(xa).attemptSql
      n <- sql"SELECT count(*) FROM annotation_set".query[Int].unique.transact(xa)
    } yield {
      assertEquals(res.left.toOption.map(_.getSQLState), Some("23505"))
      assertEquals(n, 1)
    }
  }

  dbTest("a non-default second set can be inserted directly") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      id <- sql"SELECT id FROM assembly".query[Long].unique.transact(xa)
      res <- CatalogSql.insertAnnotationSet(id, "second", "NCBI RefSeq", "TEST2", false).run.transact(xa).attemptSql
    } yield assertEquals(res, Right(1))
  }

  dbTest("the database rejects an alias equal to the sequence name") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      id <- sql"SELECT id FROM assembly".query[Long].unique.transact(xa)
      res <- CatalogSql.insertSequence
        .updateMany(List(CatalogSql.SequenceInsert(id, 10, "Z", 5L, List("Z"))))
        .transact(xa)
        .attemptSql
    } yield assert(res.isLeft)
  }

  private def insertAliases(xa: Transactor[IO], aliases: List[String]): IO[Either[java.sql.SQLException, Int]] =
    for {
      id <- sql"SELECT id FROM assembly".query[Long].unique.transact(xa)
      res <- CatalogSql.insertSequence
        .updateMany(List(CatalogSql.SequenceInsert(id, 10, "Z", 5L, aliases)))
        .transact(xa)
        .attemptSql
    } yield res

  private def assertAliasRejected(label: String, aliases: List[String]): Unit =
    dbTest(s"the database rejects an alias that is $label (check_violation)") { xa =>
      for {
        _ <- registrar(xa).register(tiny)
        res <- insertAliases(xa, aliases)
        n <- sql"SELECT count(*) FROM sequence".query[Int].unique.transact(xa)
      } yield {
        assertEquals(res.left.toOption.map(_.getSQLState), Some("23514"))
        assertEquals(n, 3)
      }
    }

  assertAliasRejected("empty", List(""))
  assertAliasRejected("containing a space", List("a b"))
  assertAliasRejected("256 characters", List("a" * 256))
  assertAliasRejected("one bad among valid ones", List("ok", "bad one"))

  dbTest("the database accepts valid aliases, 255 characters, and an empty array") { xa =>
    for {
      _ <- registrar(xa).register(tiny)
      id <- sql"SELECT id FROM assembly".query[Long].unique.transact(xa)
      one <- CatalogSql.insertSequence
        .updateMany(List(CatalogSql.SequenceInsert(id, 10, "Z1", 5L, List("alias_1", "a" * 255, "!~"))))
        .transact(xa)
        .attemptSql
      two <- CatalogSql.insertSequence
        .updateMany(List(CatalogSql.SequenceInsert(id, 11, "Z2", 5L, Nil)))
        .transact(xa)
        .attemptSql
    } yield {
      assertEquals(one, Right(1))
      assertEquals(two, Right(1))
    }
  }
}
