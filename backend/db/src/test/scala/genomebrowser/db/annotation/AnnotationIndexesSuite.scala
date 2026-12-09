package genomebrowser.db.annotation

import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.catalog.{Accession, AnnotationSetId}
import genomebrowser.testkit.AnnotationFixtures
import munit.CatsEffectSuite

import java.nio.file.{Files, Path, Paths}
import scala.concurrent.duration.*

class AnnotationIndexesSuite extends CatsEffectSuite {
  private val acc = AnnotationFixtures.tinyAssembly
  private val set = AnnotationFixtures.tinySet
  private val otherSet =
    AnnotationSetId.from("other-set").fold(e => throw new IllegalStateException(e.message), identity)
  private val index: AnnotationIndex = AnnotationFixtures.tinyIndex

  private type Loader = (Accession, AnnotationSetId) => IO[Either[AnnotationReadError, AnnotationIndex]]

  private def failure(msg: String): AnnotationReadError = AnnotationReadError.Unreadable(Paths.get("x"), msg)

  private def available(l: IndexLookup): AnnotationIndex = l match {
    case IndexLookup.Available(i)   => i
    case IndexLookup.Unavailable(e) => fail(s"expected Available, got ${e.message}")
  }

  /** A loader that counts calls and parks each in `gate` before answering with `answer`. */
  private def gated(
      calls: Ref[IO, Int],
      started: Deferred[IO, Unit],
      gate: Deferred[IO, Unit],
      answer: IO[Either[AnnotationReadError, AnnotationIndex]]
  ): Loader = (_, _) => calls.update(_ + 1) *> started.complete(()).void *> gate.get *> answer

  test("20 concurrent first lookups load once and all get the same index") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, IO.pure(Right(index))))
      fibers <- List.fill(20)(indexes.lookup(acc, set)).traverse(_.start)
      _ <- started.get
      _ <- gate.complete(())
      results <- fibers.traverse(_.joinWithNever)
      n <- calls.get
    } yield {
      assertEquals(n, 1)
      results.foreach(r => assert(available(r) eq index))
    }
  }

  test("later lookups are served from the cache without loading again") {
    for {
      calls <- Ref.of[IO, Int](0)
      indexes <- AnnotationIndexes.cached[IO]((_, _) => calls.update(_ + 1).as(Right(index)))
      a <- indexes.lookup(acc, set)
      b <- indexes.lookup(acc, set)
      n <- calls.get
    } yield {
      assertEquals(n, 1)
      assert(available(a) eq available(b))
    }
  }

  test("distinct keys load separately and each keeps its own index") {
    for {
      calls <- Ref.of[IO, List[(Accession, AnnotationSetId)]](Nil)
      other <- IO.fromEither(
        AnnotationIndex.build(List("##gff-version 3")).leftMap(e => new RuntimeException(e.message))
      )
      indexes <- AnnotationIndexes.cached[IO]((a, s) =>
        calls.update((a, s) :: _).as(Right(if (s == set) index else other))
      )
      a <- indexes.lookup(acc, set)
      b <- indexes.lookup(acc, otherSet)
      a2 <- indexes.lookup(acc, set)
      b2 <- indexes.lookup(acc, otherSet)
      loaded <- calls.get
    } yield {
      assertEquals(loaded.toSet, Set((acc, set), (acc, otherSet)))
      assertEquals(loaded.size, 2)
      assert(available(a) eq index)
      assert(available(b) eq other)
      assert(available(a2) eq index)
      assert(available(b2) eq other)
    }
  }

  test("a failure is returned to every waiter") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      err = failure("boom")
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, IO.pure(Left(err))))
      fibers <- List.fill(8)(indexes.lookup(acc, set)).traverse(_.start)
      _ <- started.get
      _ <- gate.complete(())
      results <- fibers.traverse(_.joinWithNever)
    } yield results.foreach {
      case IndexLookup.Unavailable(e) => assertEquals(e, err)
      case other                      => fail(s"expected Unavailable, got $other")
    }
  }

  test("a failure is not cached: the next lookup retries and can succeed") {
    for {
      calls <- Ref.of[IO, Int](0)
      healthy <- Ref.of[IO, Boolean](false)
      indexes <- AnnotationIndexes.cached[IO] { (_, _) =>
        calls.update(_ + 1) *> healthy.get.map(ok => if (ok) Right(index) else Left(failure("not yet")))
      }
      first <- indexes.lookup(acc, set)
      second <- indexes.lookup(acc, set)
      _ <- healthy.set(true)
      third <- indexes.lookup(acc, set)
      fourth <- indexes.lookup(acc, set)
      n <- calls.get
    } yield {
      assert(first.isInstanceOf[IndexLookup.Unavailable])
      assert(second.isInstanceOf[IndexLookup.Unavailable])
      assert(available(third) eq index)
      assert(available(fourth) eq index)
      assertEquals(n, 3) // two failures, one success, then cached
    }
  }

  test("a loader that raises gives Unavailable(Unreadable), is not cached, and the next lookup retries") {
    for {
      calls <- Ref.of[IO, Int](0)
      indexes <- AnnotationIndexes.cached[IO] { (_, _) =>
        calls.updateAndGet(_ + 1).flatMap { n =>
          if (n == 1) IO.raiseError[Either[AnnotationReadError, AnnotationIndex]](new RuntimeException("raised"))
          else IO.pure(Right(index))
        }
      }
      first <- indexes.lookup(acc, set).attempt.timeout(2.seconds)
      second <- indexes.lookup(acc, set).attempt.timeout(2.seconds)
    } yield {
      first match {
        case Right(IndexLookup.Unavailable(e: AnnotationReadError.Unreadable)) =>
          assert(e.message.contains("raised"), e.message)
        case other => fail(s"expected Unavailable(Unreadable), got $other")
      }
      assert(second.exists(available(_) eq index), second.toString)
    }
  }

  test("a lookup arriving while a load is in flight waits and gets the same result") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, IO.pure(Right(index))))
      owner <- indexes.lookup(acc, set).start
      _ <- started.get // the entry now exists and is incomplete
      late <- indexes.lookup(acc, set).start
      _ <- IO.cede
      _ <- gate.complete(())
      a <- owner.joinWithNever
      b <- late.joinWithNever
      n <- calls.get
    } yield {
      assert(available(a) eq index)
      assert(available(b) eq index)
      assertEquals(n, 1)
    }
  }

  test("a late waiter on a load that fails gets Unavailable, and a later lookup retries") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      healthy <- Ref.of[IO, Boolean](false)
      answer = healthy.get.map(ok => if (ok) Right(index) else Left(failure("down")))
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, answer))
      owner <- indexes.lookup(acc, set).start
      _ <- started.get
      late <- indexes.lookup(acc, set).start
      _ <- IO.cede
      _ <- gate.complete(())
      a <- owner.joinWithNever
      b <- late.joinWithNever
      _ <- healthy.set(true)
      next <- indexes.lookup(acc, set)
      n <- calls.get
    } yield {
      assert(a.isInstanceOf[IndexLookup.Unavailable])
      assert(b.isInstanceOf[IndexLookup.Unavailable])
      assert(available(next) eq index)
      assert(n >= 2, s"expected a retry, loads=$n")
    }
  }

  test("a failing key does not affect another key") {
    for {
      indexes <- AnnotationIndexes.cached[IO]((_, s) => IO.pure(if (s == set) Right(index) else Left(failure("no"))))
      good <- indexes.lookup(acc, set)
      bad <- indexes.lookup(acc, otherSet)
    } yield {
      assert(available(good) eq index)
      assert(bad.isInstanceOf[IndexLookup.Unavailable])
    }
  }

  test("cancelling a waiter does not break the load for the owner or later lookups") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, IO.pure(Right(index))))
      owner <- indexes.lookup(acc, set).start
      _ <- started.get
      waiter <- indexes.lookup(acc, set).start
      _ <- waiter.cancel
      _ <- gate.complete(())
      ownerResult <- owner.joinWithNever
      later <- indexes.lookup(acc, set)
      n <- calls.get
    } yield {
      assert(available(ownerResult) eq index)
      assert(available(later) eq index)
      assertEquals(n, 1)
    }
  }

  test("cancelling the owner does not break the load for the other waiters") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, IO.pure(Right(index))))
      owner <- indexes.lookup(acc, set).start
      _ <- started.get
      waiter <- indexes.lookup(acc, set).start
      cancelling <- owner.cancel.start // the load is uncancelable, so this waits for the gate
      _ <- gate.complete(())
      _ <- cancelling.joinWithNever
      waiterResult <- waiter.joinWithNever
      later <- indexes.lookup(acc, set)
      n <- calls.get
    } yield {
      assert(available(waiterResult) eq index)
      assert(available(later) eq index)
      assertEquals(n, 1)
    }
  }

  test("a cancelled owner whose load fails leaves nothing cached: the next lookup retries") {
    for {
      calls <- Ref.of[IO, Int](0)
      started <- Deferred[IO, Unit]
      gate <- Deferred[IO, Unit]
      healthy <- Ref.of[IO, Boolean](false)
      answer = healthy.get.map(ok => if (ok) Right(index) else Left(failure("down")))
      indexes <- AnnotationIndexes.cached[IO](gated(calls, started, gate, answer))
      owner <- indexes.lookup(acc, set).start
      _ <- started.get
      cancelling <- owner.cancel.start
      _ <- gate.complete(())
      _ <- cancelling.joinWithNever
      _ <- healthy.set(true)
      next <- indexes.lookup(acc, set)
    } yield assert(available(next) eq index)
  }

  test("fixed returns the given indexes and Unavailable(Missing) for any other key") {
    val indexes = AnnotationIndexes.fixed[IO](Map((acc, set) -> index))
    for {
      hit <- indexes.lookup(acc, set)
      miss <- indexes.lookup(acc, otherSet)
      otherAcc <- IO.fromEither(Accession.from("GCF_000000002.1").leftMap(e => new RuntimeException(e.message)))
      miss2 <- indexes.lookup(otherAcc, set)
    } yield {
      assert(available(hit) eq index)
      List(miss, miss2).foreach {
        case IndexLookup.Unavailable(_: AnnotationReadError.Missing) => ()
        case other => fail(s"expected Unavailable(Missing), got $other")
      }
    }
  }

  test("fixed with no indexes is Unavailable for everything") {
    AnnotationIndexes.fixed[IO](Map.empty).lookup(acc, set).map(r => assert(r.isInstanceOf[IndexLookup.Unavailable]))
  }

  test("files: end to end against the fixture data dir, parsed once and cached") {
    AnnotationFixtures.dataDir.use { dir =>
      for {
        indexes <- AnnotationIndexes.files[IO](dir)
        a <- indexes.lookup(acc, set)
        b <- indexes.lookup(acc, set)
      } yield {
        val i = available(a)
        assertEquals(i.geneCount, index.geneCount)
        assertEquals(i.hostCount, index.hostCount)
        assert(i eq available(b))
      }
    }
  }

  test("files: an unknown set is Unavailable and a set that appears later is picked up without restart") {
    AnnotationFixtures.dataDir.use { dir =>
      for {
        indexes <- AnnotationIndexes.files[IO](dir)
        before <- indexes.lookup(acc, otherSet)
        _ <- IO.blocking(copySet(dir, set, otherSet))
        after <- indexes.lookup(acc, otherSet)
      } yield {
        assert(before.isInstanceOf[IndexLookup.Unavailable], before)
        assertEquals(available(after).geneCount, index.geneCount)
      }
    }
  }

  test("files: a missing mount is Unavailable(NotImported), then works once the files appear") {
    AnnotationFixtures.dataDir.use { dir =>
      val mount = dir.resolve("mount")
      for {
        indexes <- AnnotationIndexes.files[IO](mount)
        before <- indexes.lookup(acc, set)
        _ <- IO.blocking {
          Files.createDirectories(mount)
          copyTree(dir.resolve(acc.value), mount.resolve(acc.value))
        }
        after <- indexes.lookup(acc, set)
      } yield {
        before match {
          case IndexLookup.Unavailable(_: AnnotationReadError.NotImported) => ()
          case other                                                       => fail(s"expected NotImported, got $other")
        }
        assertEquals(available(after).hostCount, index.hostCount)
      }
    }
  }

  private def copySet(dir: Path, from: AnnotationSetId, to: AnnotationSetId): Unit =
    copyTree(dir.resolve(acc.value).resolve(from.value), dir.resolve(acc.value).resolve(to.value))

  private def copyTree(from: Path, to: Path): Unit = {
    Files.createDirectories(to)
    val s = Files.list(from)
    try
      s.forEach { p =>
        if (Files.isDirectory(p)) copyTree(p, to.resolve(p.getFileName))
        else { Files.copy(p, to.resolve(p.getFileName)); () }
      }
    finally s.close()
  }
}
