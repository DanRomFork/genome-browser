package genomebrowser.cli.register

import cats.effect.IO
import genomebrowser.cli.register.ImportFixtures.*
import genomebrowser.testkit.CatalogFixtures
import munit.CatsEffectSuite

import java.nio.file.{Files, Path}

class ImportDirectorySuite extends CatsEffectSuite {
  private val tmp = FunFixture[Path](_ => Files.createTempDirectory("import-dir"), _ => ())

  private def readProblems(dir: Path): IO[List[String]] =
    ImportDirectory.read(dir).map(_.left.getOrElse(fail("expected problems, got a registration")))

  tmp.test("a complete directory reads as the tiny fixture") { root =>
    val dir = write(root, validLayout())
    ImportDirectory.read(dir).map(r => assertEquals(r, Right(CatalogFixtures.tiny)))
  }

  tmp.test("a trailing slash or dot segments in the path do not matter") { root =>
    val dir = write(root, validLayout())
    ImportDirectory.read(dir.resolve("..").resolve(SetId)).map(r => assertEquals(r, Right(CatalogFixtures.tiny)))
  }

  private val required = validLayout().files.keys.toList.sorted
  required.foreach { rel =>
    tmp.test(s"missing $rel is named") { root =>
      val dir = write(root, validLayout().without(rel))
      readProblems(dir).map { ps =>
        assert(ps.exists(p => p.contains("missing or empty") && p.contains(rel.split('/').last)), ps.toString)
      }
    }
    tmp.test(s"empty $rel is named") { root =>
      val dir = write(root, validLayout().`with`(rel, ""))
      readProblems(dir).map { ps =>
        assert(ps.exists(p => p.contains("missing or empty") && p.contains(rel.split('/').last)), ps.toString)
      }
    }
  }

  tmp.test("a directory in place of a file counts as missing") { root =>
    val dir = write(root, validLayout().without("sequence/genomic.fna.gz"))
    Files.createDirectories(dir.getParent.resolve("sequence/genomic.fna.gz"))
    readProblems(dir).map(ps => assert(ps.exists(_.contains("genomic.fna.gz")), ps.toString))
  }

  tmp.test("a set directory whose name differs from annotation_set is rejected") { root =>
    val layout = validLayout(set = "other-name").`with`("other-name/manifest.tsv", manifestTsv(set = SetId))
    readProblems(write(root, layout, set = "other-name")).map { ps =>
      assertEquals(ps.size, 1)
      assert(ps.head.contains("annotation_set") && ps.head.contains("other-name"), ps.toString)
    }
  }

  tmp.test("a parent directory that is not the accession is rejected in both manifests") { root =>
    val dir = write(root, validLayout(), accession = "GCF_999999999.9")
    readProblems(dir).map { ps =>
      assert(ps.exists(_.contains("manifest.tsv")), ps.toString)
      assert(ps.exists(_.contains("assembly.tsv")), ps.toString)
      assert(ps.forall(!_.contains("missing")), ps.toString)
    }
  }

  tmp.test("only the manifest accession differs") { root =>
    val layout = validLayout().`with`(s"$SetId/manifest.tsv", manifestTsv(accession = "GCF_000000002.1"))
    readProblems(write(root, layout)).map { ps =>
      assertEquals(ps.size, 1)
      assert(ps.head.contains("manifest.tsv"), ps.toString)
    }
  }

  tmp.test("only the assembly.tsv accession differs") { root =>
    val layout = validLayout().`with`("sequence/assembly.tsv", assemblyTsv(accession = "GCF_000000002.1"))
    readProblems(write(root, layout)).map { ps =>
      assertEquals(ps.size, 1)
      assert(ps.head.contains("assembly.tsv"), ps.toString)
    }
  }

  tmp.test("an alias that clashes with another sequence's name is reported") { root =>
    val clash = aliases.replace("chr1", "NC_000002.1")
    val dir = write(root, validLayout().`with`("sequence/aliases.txt", clash))
    readProblems(dir).map(ps => assert(ps.exists(_.contains("NC_000002.1")), ps.toString))
  }

  tmp.test("an invalid manifest is prefixed with its file name") { root =>
    val dir = write(root, validLayout().`with`(s"$SetId/manifest.tsv", "format\t1\n"))
    readProblems(dir).map(ps =>
      assert(ps.exists(p => p.startsWith("manifest.tsv:") && p.contains("annotation_set")), ps.toString)
    )
  }

  tmp.test("aliases out of fai order are reported") { root =>
    val swapped = aliases.linesIterator.toList.reverse.mkString("\n") + "\n"
    readProblems(write(root, validLayout().`with`("sequence/aliases.txt", swapped)))
      .map(ps => assert(ps.exists(_.contains("order")), ps.toString))
  }

  tmp.test("a nonexistent directory reports missing files rather than throwing") { root =>
    readProblems(root.resolve("GCF_000000001.1").resolve(SetId)).map(ps => assert(ps.nonEmpty))
  }

  tmp.test("every problem is reported, not just the first") { root =>
    val layout = validLayout()
      .without("sequence/genomic.fna.gz.gzi")
      .`with`(s"$SetId/genes.gff.gz.tbi", "")
      .`with`("sequence/genomic.fna.gz.fai", "a\t0\t0\t80\t81\n")
      .`with`(s"$SetId/manifest.tsv", manifestTsv(set = "elsewhere"))
    val dir = write(root, layout, accession = "GCF_999999999.9")
    readProblems(dir).map { ps =>
      assert(ps.exists(_.contains("genomic.fna.gz.gzi")), ps.toString)
      assert(ps.exists(_.contains("genes.gff.gz.tbi")), ps.toString)
      assert(ps.exists(_.contains("fai")), ps.toString)
      assert(ps.exists(_.contains("annotation_set")), ps.toString)
      assert(ps.exists(_.contains("parent directory")), ps.toString)
    }
  }

  private def crlf(t: String): String = t.replace("\n", "\r\n")

  tmp.test("CRLF line endings in every text file read like LF") { root =>
    val layout = validLayout()
      .`with`("sequence/genomic.fna.gz.fai", crlf(fai))
      .`with`("sequence/aliases.txt", crlf(aliases))
      .`with`("sequence/assembly.tsv", crlf(assemblyTsv()))
      .`with`(s"$SetId/manifest.tsv", crlf(manifestTsv()))
    ImportDirectory.read(write(root, layout)).map(r => assertEquals(r, Right(CatalogFixtures.tiny)))
  }

  tmp.test("a UTF-8 BOM in assembly.tsv is reported, not a crash") { root =>
    val layout = validLayout().`with`("sequence/assembly.tsv", "﻿" + assemblyTsv())
    readProblems(write(root, layout)).map(ps => assert(ps.exists(_.contains("assembly.tsv")), ps.toString))
  }

  tmp.test("a non-UTF-8 file is reported as unreadable, naming the file") { root =>
    val dir = write(root, validLayout())
    val bytes = Array[Byte](0xff.toByte, 0xfe.toByte, 0xc3.toByte, 0x28)
    Files.write(dir.getParent.resolve("sequence/genomic.fna.gz.fai"), bytes)
    readProblems(dir).map { ps =>
      assert(ps.exists(p => p.startsWith("unreadable file:") && p.contains("genomic.fna.gz.fai")), ps.toString)
    }
  }

  tmp.test("a very long bad line is truncated in the message") { root =>
    val long = "x" * 5000
    val dir = write(root, validLayout().`with`("sequence/genomic.fna.gz.fai", s"$long\t0\t0\t80\t81\n"))
    readProblems(dir).map { ps =>
      assert(ps.nonEmpty)
      assert(ps.forall(_.length < 600), ps.map(_.length).toString)
      assert(ps.exists(_.contains("…")), ps.toString)
    }
  }

  tmp.test("many bad lines give a capped problem list ending in an 'and N more' line") { root =>
    val bad = (1 to 100).map(i => s"s$i\t0\t0\t80\t81").mkString("\n") + "\n"
    val dir = write(root, validLayout().`with`("sequence/genomic.fna.gz.fai", bad))
    readProblems(dir).map { ps =>
      val faiProblems = ps.filter(_.contains("fai"))
      assert(faiProblems.size < 100, faiProblems.size.toString)
      val more = raw"… and (\d+) more problems in .*fai.*".r
      faiProblems.last match {
        case more(n) => assertEquals(n.toInt + faiProblems.size - 1, 100)
        case other   => fail(s"expected an 'and N more' line, got: $other")
      }
    }
  }
}
