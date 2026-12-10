package genomebrowser.db.annotation

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.sun.management.UnixOperatingSystemMXBean
import genomebrowser.domain.catalog.{Accession, AnnotationSetId, DataLayout}
import genomebrowser.testkit.AnnotationFixtures
import munit.CatsEffectSuite

import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPOutputStream

class AnnotationFilesSuite extends CatsEffectSuite {
  private val acc = AnnotationFixtures.tinyAssembly
  private val set = AnnotationFixtures.tinySet

  private def setDir(dir: Path): Path = dir.resolve(DataLayout.annotationDir(acc, set))
  private def gffPath(dir: Path): Path = setDir(dir).resolve(DataLayout.AnnotationFiles.Gff)
  private def manifestPath(dir: Path): Path = setDir(dir).resolve(DataLayout.AnnotationFiles.Manifest)

  private def gzip(text: String): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val g = new GZIPOutputStream(out)
    g.write(text.getBytes(StandardCharsets.UTF_8))
    g.close()
    out.toByteArray
  }

  private val layout: Resource[IO, Path] = AnnotationFixtures.dataDir

  private def read(dir: Path, a: Accession = acc, s: AnnotationSetId = set) =
    AnnotationFiles.read[IO](dir, a, s)

  test("reads the fixture layout into the same index the fixture builds directly") {
    layout.use(dir =>
      read(dir).map {
        case Right(index) =>
          assertEquals(index.geneCount, AnnotationFixtures.tinyIndex.geneCount)
          assertEquals(index.hostCount, AnnotationFixtures.tinyIndex.hostCount)
          assert(index.host("rna-XM_900001.1").isDefined)
          assert(index.gene("gene-LOC900001").isDefined)
        case Left(e) => fail(s"expected an index: ${e.message}")
      }
    )
  }

  test("a data dir written with a non-normalised path still reads") {
    layout.use { dir =>
      val roundabout = dir.resolve("sub").resolve("..")
      read(roundabout).map(r => assert(r.isRight, r.toString))
    }
  }

  test("NotImported when manifest.tsv is missing, even though genes.gff.gz is there") {
    layout.use { dir =>
      IO.blocking(Files.delete(manifestPath(dir))) *> read(dir).map {
        case Left(AnnotationReadError.NotImported(p)) => assertEquals(p, manifestPath(dir).normalize)
        case other                                    => fail(s"expected NotImported, got $other")
      }
    }
  }

  test("NotImported for a data dir that does not exist (mount missing)") {
    layout.use { dir =>
      read(dir.resolve("absent")).map(r => assert(r.left.exists(_.isInstanceOf[AnnotationReadError.NotImported]), r))
    }
  }

  test("NotImported for an empty data dir") {
    Resource
      .make(IO.blocking(Files.createTempDirectory("empty-data")))(d => IO.blocking(Files.delete(d)))
      .use(d => read(d).map(r => assert(r.left.exists(_.isInstanceOf[AnnotationReadError.NotImported]), r)))
  }

  test("Missing when genes.gff.gz is missing but the manifest exists") {
    layout.use { dir =>
      IO.blocking(Files.delete(gffPath(dir))) *> read(dir).map {
        case Left(AnnotationReadError.Missing(p)) => assertEquals(p, gffPath(dir).normalize)
        case other                                => fail(s"expected Missing, got $other")
      }
    }
  }

  test("Malformed carries the path and the 1-based line of a bad GFF line") {
    layout.use { dir =>
      val text = "##gff-version 3\n" +
        "NC_000001.1\tGnomon\tgene\t201\t1400\t.\t+\t.\tID=g1\n" +
        "this line is not gff\n"
      IO.blocking(Files.write(gffPath(dir), gzip(text))) *> read(dir).map {
        case Left(m @ AnnotationReadError.Malformed(p, err)) =>
          assertEquals(p, gffPath(dir).normalize)
          assertEquals(err.line, 3L)
          assert(m.message.contains("line 3"), m.message)
        case other => fail(s"expected Malformed, got $other")
      }
    }
  }

  test("Malformed on a bad coordinate reports its line, after comments and blanks") {
    layout.use { dir =>
      val text = "##gff-version 3\n\n# a comment\nNC_000001.1\tGnomon\tgene\t900\t100\t.\t+\t.\tID=g1\n"
      IO.blocking(Files.write(gffPath(dir), gzip(text))) *> read(dir).map {
        case Left(AnnotationReadError.Malformed(_, err)) => assertEquals(err.line, 4L)
        case other                                       => fail(s"expected Malformed, got $other")
      }
    }
  }

  test("Unreadable for a truncated gzip") {
    layout.use { dir =>
      for {
        bytes <- IO.blocking(Files.readAllBytes(gffPath(dir)))
        _ <- IO.blocking(Files.write(gffPath(dir), bytes.take(bytes.length / 2)))
        r <- read(dir)
      } yield r match {
        case Left(_: AnnotationReadError.Unreadable) => ()
        case other                                   => fail(s"expected Unreadable, got $other")
      }
    }
  }

  test("Unreadable for a file that is not gzip at all") {
    layout.use { dir =>
      IO.blocking(Files.writeString(gffPath(dir), "plain text, not gzip")) *> read(dir).map(r =>
        assert(r.left.exists(_.isInstanceOf[AnnotationReadError.Unreadable]), r)
      )
    }
  }

  test("a genes.gff.gz that is a directory is an error value, never an exception") {
    layout.use { dir =>
      IO.blocking {
        Files.delete(gffPath(dir))
        Files.createDirectory(gffPath(dir))
      } *> read(dir).map(r => assert(r.isLeft, r))
    }
  }

  test("an empty (but valid) gzip gives an empty index, not an error") {
    layout.use { dir =>
      IO.blocking(Files.write(gffPath(dir), gzip(""))) *> read(dir).map {
        case Right(index) => assertEquals((index.geneCount, index.hostCount), (0, 0))
        case Left(e)      => fail(e.message)
      }
    }
  }

  test("identifier types forbid path traversal before a path is built") {
    List("..", "../x", "a/b", "a\\b", "/etc", "", ".hidden/../x").foreach { s =>
      assert(AnnotationSetId.from(s).isLeft, s"set id '$s' was accepted")
    }
    List("..", "../x", "GCF_000000001.1/../..", "GCF_000000001.1/x", "").foreach { s =>
      assert(Accession.from(s).isLeft, s"accession '$s' was accepted")
    }
  }

  test("a set id with dots stays inside the data dir (a literal directory name, not a traversal)") {
    layout.use { dir =>
      AnnotationSetId.from("a..").toOption match {
        case None        => IO.unit // the pattern forbids it: nothing to read
        case Some(dotty) =>
          // Nothing exists there, so NotImported; and it is never resolved outside dir.
          read(dir, acc, dotty).map {
            case Left(AnnotationReadError.NotImported(p)) => assert(p.startsWith(dir.toAbsolutePath.normalize), p)
            case other                                    => fail(s"unexpected $other")
          }
      }
    }
  }

  // Two leak checks. On Windows, deleting a file with an open handle fails, so the final delete catches a leak. On
  // Unix-like systems that delete succeeds regardless, so there we compare the JVM's open file descriptor count before
  // and after the reads. A leak costs at least one descriptor per read (200 in total); the tolerance only absorbs
  // descriptors that other threads (the Testcontainers client, the JIT, GC logs) may open or close meanwhile, and is
  // far below 200.
  private val fdTolerance = 20L

  private def openFds: Option[Long] =
    ManagementFactory.getOperatingSystemMXBean match {
      case unix: UnixOperatingSystemMXBean => Some(unix.getOpenFileDescriptorCount)
      case _                               => None // Windows: rely on the delete
    }

  private def noLeak(name: String, content: Array[Byte]): Unit =
    test(s"no file handle is leaked by repeated Unreadable reads of $name") {
      layout.use { dir =>
        for {
          _ <- IO.blocking(Files.write(gffPath(dir), content))
          _ <- IO.blocking(System.gc()) // let unrelated garbage (and its descriptors) go before measuring
          before <- IO.blocking(openFds)
          results <- (1 to 200).toList.traverse(_ => read(dir))
          after <- IO.blocking(openFds)
          _ <- IO.blocking(Files.delete(gffPath(dir))) // fails on Windows while a handle is open
        } yield {
          assertEquals(results.size, 200)
          results.foreach(r => assert(r.left.exists(_.isInstanceOf[AnnotationReadError.Unreadable]), r))
          assert(!Files.exists(gffPath(dir)))
          (before, after).tupled.foreach { case (b, a) =>
            assert(a - b <= fdTolerance, s"open file descriptors grew from $b to $a over 200 failed reads")
          }
        }
      }
    }

  noLeak("a non-gzip file", "plain text, not gzip".getBytes(StandardCharsets.UTF_8))
  noLeak("an empty file", Array.emptyByteArray)
}
