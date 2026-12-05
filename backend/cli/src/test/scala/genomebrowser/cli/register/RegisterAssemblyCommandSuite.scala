package genomebrowser.cli.register

import cats.effect.{ExitCode, IO}
import doobie.implicits.*
import genomebrowser.cli.register.ImportFixtures.*
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.testkit.DatabaseSuite

import java.nio.file.{Files, Path}
import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

class RegisterAssemblyCommandSuite extends DatabaseSuite {

  private def tempRoot: IO[Path] = IO.blocking(Files.createTempDirectory("register"))

  private def counts(xa: doobie.Transactor[IO]): IO[(Int, Int, Int, Int)] =
    sql"""SELECT (SELECT count(*) FROM organism), (SELECT count(*) FROM assembly),
                 (SELECT count(*) FROM sequence), (SELECT count(*) FROM annotation_set)"""
      .query[(Int, Int, Int, Int)]
      .unique
      .transact(xa)

  private def exec(dir: Path, xa: doobie.Transactor[IO]): IO[(ExitCode, ImportFixtures.TestConsole)] = {
    val console = new ImportFixtures.TestConsole
    RegisterAssemblyCommand.execute(dir, CatalogRegistrar.database[IO](xa))(console).map(_ -> console)
  }

  dbTest("a new assembly registers with exit 0 and exactly one stdout line") { xa =>
    for {
      root <- tempRoot
      r <- exec(write(root, validLayout()), xa)
      n <- counts(xa)
    } yield {
      val (code, c) = r
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout, List(s"registered $AccNo $SetId (new assembly, 3 sequences, default)"))
      assertEquals(c.stderr, Nil)
      assertEquals(n, (1, 1, 3, 1))
    }
  }

  dbTest("a re-run exits 0, says already registered, and changes nothing") { xa =>
    for {
      root <- tempRoot
      dir = write(root, validLayout())
      _ <- exec(dir, xa)
      before <- counts(xa)
      r <- exec(dir, xa)
      after <- counts(xa)
    } yield {
      val (code, c) = r
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout, List(s"already registered $AccNo $SetId; nothing changed"))
      assertEquals(c.stderr, Nil)
      assertEquals(after, before)
    }
  }

  dbTest("a second release registers as an existing assembly, not default") { xa =>
    for {
      root <- tempRoot
      _ <- exec(write(root, validLayout()), xa)
      dir2 = write(root, validLayout(set = "ncbi-refseq-test2", release = "TEST2"), set = "ncbi-refseq-test2")
      r <- exec(dir2, xa)
      n <- counts(xa)
    } yield {
      val (code, c) = r
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout, List(s"registered $AccNo ncbi-refseq-test2 (existing assembly, not default)"))
      assertEquals(n, (1, 1, 3, 2))
    }
  }

  dbTest("conflicting sequences exit 3 with one stderr line, nothing on stdout, nothing written") { xa =>
    val otherFai = "NC_000001.1\t4999\t64\t80\t81\nNC_000002.1\t3000\t5200\t80\t81\nNW_000003.1\t800\t8300\t80\t81\n"
    for {
      root <- tempRoot
      _ <- exec(write(root, validLayout()), xa)
      before <- counts(xa)
      root2 <- tempRoot
      dir2 = write(
        root2,
        validLayout(set = "ncbi-refseq-test2", release = "TEST2").`with`("sequence/genomic.fna.gz.fai", otherFai),
        set = "ncbi-refseq-test2"
      )
      r <- exec(dir2, xa)
      after <- counts(xa)
    } yield {
      val (code, c) = r
      assertEquals(code, ExitCode(3))
      assertEquals(c.stderr.size, 1)
      assertEquals(c.stdout, Nil)
      assertEquals(after, before)
    }
  }

  dbTest("an invalid directory exits 2, lists problems on stderr, writes nothing") { xa =>
    for {
      root <- tempRoot
      dir = write(root, validLayout().without("sequence/aliases.txt").without("sequence/genomic.fna.gz.gzi"))
      r <- exec(dir, xa)
      n <- counts(xa)
    } yield {
      val (code, c) = r
      assertEquals(code, ExitCode(2))
      assertEquals(c.stdout, Nil)
      assert(c.stderr.exists(_.contains("aliases.txt")))
      assert(c.stderr.exists(_.contains("genomic.fna.gz.gzi")))
      assertEquals(n, (0, 0, 0, 0))
    }
  }

  // run
  private def captureStderr[A](io: IO[A]): IO[(A, String)] = IO.defer {
    val original = System.err
    val buffer = new java.io.ByteArrayOutputStream()
    val ps = new java.io.PrintStream(buffer, true, "UTF-8")
    IO(System.setErr(ps)) *> io.guarantee(IO(System.setErr(original))).map(a => a -> buffer.toString("UTF-8"))
  }

  test("run without DB_PASSWORD exits 1 with exactly 'Missing DB_PASSWORD' on stderr") {
    captureStderr(
      RegisterAssemblyCommand.run(Path.of("/does/not/matter"))(
        fakeEnv(Map("DB_URL" -> "jdbc:postgresql://localhost:1/x"))
      )
    ).map { case (code, err) =>
      assertEquals(code, ExitCode.Error)
      assertEquals(err.linesIterator.toList, List("Missing DB_PASSWORD"))
    }
  }

  test("run with an invalid directory and an unreachable DB exits 2 quickly, proving no DB access") {
    val env = fakeEnv(Map("DB_URL" -> "jdbc:postgresql://localhost:1/x", "DB_USER" -> "u", "DB_PASSWORD" -> "p"))
    for {
      root <- tempRoot
      dir = write(root, validLayout().without("sequence/assembly.tsv"))
      r <- captureStderr(RegisterAssemblyCommand.run(dir)(env)).timeout(5.seconds)
    } yield {
      val (code, err) = r
      assertEquals(code, ExitCode(2))
      assert(err.contains("assembly.tsv"), err)
    }
  }

  test("run with a valid directory migrates a fresh database and registers (committing)") {
    val db = database()
    val name = "cli_" + UUID.randomUUID().toString.replace("-", "")
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    val env = fakeEnv(Map("DB_URL" -> url, "DB_USER" -> db.username, "DB_PASSWORD" -> db.password))
    def query(sql: String): IO[Int] = IO.blocking {
      val c = DriverManager.getConnection(url, db.username, db.password)
      try {
        val rs = c.createStatement().executeQuery(sql)
        rs.next()
        rs.getInt(1)
      } finally c.close()
    }
    for {
      _ <- IO.blocking {
        val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
        try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
        finally admin.close()
      }
      root <- tempRoot
      dir = write(root, validLayout())
      code <- RegisterAssemblyCommand.run(dir)(env)
      migrations <- query("select count(*) from flyway_schema_history")
      assemblies <- query("select count(*) from assembly")
      sequences <- query("select count(*) from sequence")
      defaults <- query("select count(*) from annotation_set where is_default")
      again <- RegisterAssemblyCommand.run(dir)(env)
    } yield {
      assertEquals(code, ExitCode.Success)
      assert(migrations >= 1)
      assertEquals(assemblies, 1)
      assertEquals(sequences, 3)
      assertEquals(defaults, 1)
      assertEquals(again, ExitCode.Success)
    }
  }
}
