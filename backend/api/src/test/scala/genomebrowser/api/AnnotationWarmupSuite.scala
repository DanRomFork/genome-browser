package genomebrowser.api

import cats.effect.IO
import genomebrowser.db.annotation.{AnnotationIndexes, IndexLookup}
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.domain.catalog.{Accession, AnnotationSet, AnnotationSetId, Assembly}
import genomebrowser.testkit.{AnnotationFixtures, CatalogFixtures}
import munit.CatsEffectSuite
import org.typelevel.log4cats.testing.StructuredTestingLogger
import org.typelevel.log4cats.{LoggerFactory, SelfAwareStructuredLogger}

import java.time.Instant

class AnnotationWarmupSuite extends CatsEffectSuite {
  private val acc = AnnotationFixtures.tinyAssembly
  private val good = AnnotationFixtures.tinySet
  private val missing =
    AnnotationSetId.from("no-file-set").fold(e => throw new IllegalStateException(e.message), identity)

  private def set(id: AnnotationSetId, default: Boolean) = AnnotationSet(id, "NCBI RefSeq", "R", default, Instant.EPOCH)

  private val tiny = CatalogFixtures.tiny
  private val assembly = Assembly(
    acc,
    tiny.name,
    tiny.source,
    tiny.organism,
    tiny.sequences,
    List(set(missing, default = false), set(good, default = true))
  )

  private def catalog(result: IO[List[Assembly]]): CatalogRepository[IO] = new CatalogRepository[IO] {
    override def listAssemblies: IO[List[Assembly]] = result
    override def findAssembly(accession: Accession): IO[Option[Assembly]] = IO.pure(None)
  }

  private def factory(log: StructuredTestingLogger[IO]): LoggerFactory[IO] = new LoggerFactory[IO] {
    override def getLoggerFromName(name: String): SelfAwareStructuredLogger[IO] = log
    override def fromName(name: String): IO[SelfAwareStructuredLogger[IO]] = IO.pure(log)
  }

  private val fixed: AnnotationIndexes[IO] =
    AnnotationIndexes.fixed[IO](Map((acc, good) -> AnnotationFixtures.tinyIndex))

  private def warm(cat: CatalogRepository[IO], indexes: AnnotationIndexes[IO]) =
    for {
      log <- IO(StructuredTestingLogger.impl[IO]())
      lf = factory(log)
      decorated = AnnotationWarmup.logging[IO](indexes, log)
      _ <- AnnotationWarmup.run[IO](cat, decorated)(cats.effect.Async[IO], lf)
      logged <- log.logged
    } yield logged

  test("one good and one missing set: never fails, info for the good one, error for the missing one") {
    warm(catalog(IO.pure(List(assembly))), fixed).map { logged =>
      val infos = logged.collect { case l: StructuredTestingLogger.INFO => l.message }
      val errors = logged.collect { case l: StructuredTestingLogger.ERROR => l.message }
      assertEquals(infos.size, 1, infos.toString)
      assert(infos.head.contains(s"${acc.value}/${good.value}"), infos.head)
      assert(infos.head.contains(s"${AnnotationFixtures.tinyIndex.geneCount} genes"), infos.head)
      assert(infos.head.contains(s"${AnnotationFixtures.tinyIndex.hostCount} transcripts"), infos.head)
      assertEquals(errors.size, 1, errors.toString)
      assert(errors.head.contains(s"${acc.value}/${missing.value}"), errors.head)
      assert(errors.head.contains("unavailable"), errors.head)
    }
  }

  test("a missing set does not stop the sets after it") {
    // `missing` is listed first in the assembly above; the good set after it was still warmed.
    warm(catalog(IO.pure(List(assembly))), fixed).map(logged =>
      assert(logged.exists(l => l.isInstanceOf[StructuredTestingLogger.INFO]), logged.toString)
    )
  }

  test("no assemblies: nothing logged, no failure") {
    warm(catalog(IO.pure(Nil)), fixed).map(logged => assert(logged.isEmpty, logged.toString))
  }

  test("a failing catalog is logged at error and does not fail the warm-up") {
    warm(catalog(IO.raiseError(new RuntimeException("db down"))), fixed).map { logged =>
      val errors = logged.collect { case l: StructuredTestingLogger.ERROR => l }
      assertEquals(errors.size, 1)
      assert(errors.head.message.contains("warm-up failed"), errors.head.message)
    }
  }

  test("against real files: loads the fixture set, errors for the set without files") {
    AnnotationFixtures.dataDir.use { dir =>
      AnnotationIndexes.files[IO](dir).flatMap(files => warm(catalog(IO.pure(List(assembly))), files)).map { logged =>
        assertEquals(logged.collect { case l: StructuredTestingLogger.INFO => l }.size, 1)
        assertEquals(logged.collect { case l: StructuredTestingLogger.ERROR => l }.size, 1)
      }
    }
  }

  test("an empty data dir logs an error for every set and still completes") {
    AnnotationFixtures.dataDir.use { dir =>
      AnnotationIndexes
        .files[IO](dir.resolve("not-mounted"))
        .flatMap(files => warm(catalog(IO.pure(List(assembly))), files))
        .map { logged =>
          assertEquals(logged.collect { case l: StructuredTestingLogger.ERROR => l }.size, 2)
          assertEquals(logged.collect { case l: StructuredTestingLogger.INFO => l }.size, 0)
        }
    }
  }

  test("the logging decorator logs each Unavailable at error and passes results through unchanged") {
    for {
      log <- IO(StructuredTestingLogger.impl[IO]())
      indexes = AnnotationWarmup.logging[IO](fixed, log)
      hit <- indexes.lookup(acc, good)
      miss <- indexes.lookup(acc, missing)
      logged <- log.logged
    } yield {
      assert(hit.isInstanceOf[IndexLookup.Available])
      assert(miss.isInstanceOf[IndexLookup.Unavailable])
      assertEquals(logged.size, 1)
      assert(logged.head.isInstanceOf[StructuredTestingLogger.ERROR])
    }
  }
}
