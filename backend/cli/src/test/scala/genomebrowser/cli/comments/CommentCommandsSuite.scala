package genomebrowser.cli.comments

import cats.effect.{ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Help}
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.cli.Main
import genomebrowser.cli.register.ImportFixtures.{TestConsole, fakeEnv}
import genomebrowser.db.accounts.*
import genomebrowser.db.annotation.AnnotationIndexes
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.db.comments.*
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.{AnnotationFixtures, CatalogFixtures, DatabaseSuite}

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Paths}
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

class CommentCommandsSuite extends DatabaseSuite {
  import CommentCommandsSuite.*

  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val unreachable = Map("DB_URL" -> "jdbc:postgresql://localhost:1/x", "DB_USER" -> "u", "DB_PASSWORD" -> "p")

  private def capture(io: IO[ExitCode]): IO[Out] = IO.defer {
    val (oo, oe) = (System.out, System.err)
    val (bo, be) = (new ByteArrayOutputStream(), new ByteArrayOutputStream())
    IO(System.setOut(new PrintStream(bo, true, "UTF-8"))) *> IO(System.setErr(new PrintStream(be, true, "UTF-8"))) *>
      io.guarantee(IO(System.setOut(oo)) *> IO(System.setErr(oe))).map { code =>
        Out(code, bo.toString("UTF-8").linesIterator.toList, be.toString("UTF-8").linesIterator.toList)
      }
  }

  private def freshDb(): IO[Map[String, String]] = {
    val db = database()
    val name = "cli_" + UUID.randomUUID().toString.replace("-", "")
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    IO.blocking {
      val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
      try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
      finally admin.close()
      Map("DB_URL" -> url, "DB_USER" -> db.username, "DB_PASSWORD" -> db.password)
    }
  }

  private def parse(args: String*): Either[Help, IO[ExitCode]] =
    Command("genome-browser", "t")(Main.main).parse(args.toList)

  private def userCount(vars: Map[String, String]): IO[Long] =
    IO.blocking {
      val c = DriverManager.getConnection(vars("DB_URL"), vars("DB_USER"), vars("DB_PASSWORD"))
      try {
        val rs = c.createStatement().executeQuery("SELECT count(*) FROM app_user")
        rs.next()
        rs.getLong(1)
      } finally c.close()
    }

  // ---- decline parsing

  test("parsing: comment hide --id and seed-e2e are recognised, comment hide needs --id") {
    assert(parse("comment", "hide", "--id", UUID.randomUUID().toString).isRight)
    assert(parse("seed-e2e").isRight)
    assert(parse("comment", "hide").isLeft)
    assert(parse("comment").isLeft)
  }

  // ---- comment hide (service level, rollback database)

  private def hideRun(xa: Transactor[IO], id: CommentId): IO[(ExitCode, TestConsole)] = {
    val c = new TestConsole
    CommentCommand.execute(id, CommentAdmin.database[IO](xa, IO.pure(t0)))(c).map(_ -> c)
  }

  test("hide: unknown id exits 4, stdout empty, stderr names the id (through execute)") {
    val id = CommentId(UUID.randomUUID())
    database().rollback { xa =>
      hideRun(xa, id).map { case (code, c) =>
        assertEquals(code, ExitCode(4))
        assertEquals(c.stdout, Nil)
        assertEquals(c.stderr, List(s"No comment with id ${id.value}"))
      }
    }
  }

  test("hide through run: 0 hidden, 0 already hidden, 3 deleted, 4 unknown, 2 invalid; stdout always empty") {
    freshDb().flatMap { vars =>
      val env = fakeEnv(vars)
      genomebrowser.db.Database
        .transactor[IO](genomebrowser.db.DbConfig(vars("DB_URL"), vars("DB_USER"), vars("DB_PASSWORD"), 4))
        .use { xa =>
          for {
            _ <- genomebrowser.db.Migrations.migrate[IO](xa.kernel)
            now = IO.pure(t0)
            _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
            h <- Argon2PasswordHasher.create[IO](Argon2Params.Fast)
            acc <- AccountService.database[IO](xa, h, now)
            inv <- AdminAccounts.database[IO](xa, now).createInvite(EmailAddress.from("ann@example.org").toOption.get)
            token = inv match {
              case InviteResult.Issued(i) => i.token
              case other                  => fail(other.toString)
            }
            signed <- acc.signUp(
              NewAccount
                .from(token.value, "ann@example.org", "Ann", "correct horse battery", acceptTerms = true)
                .toOption
                .get
            )
            user = signed match {
              case SignUpResult.SignedUp(u, _) => u
              case other                       => fail(other.toString)
            }
            comments = CommentService.database[IO](
              xa,
              now,
              AnnotationIndexes.fixed[IO](
                Map((AnnotationFixtures.tinyAssembly, AnnotationFixtures.tinySet) -> AnnotationFixtures.tinyIndex)
              )
            )
            req = NewThread
              .from(UUID.randomUUID(), "GCF_000000001.1", "NC_000001.1", 100, 200, "opening", None)
              .fold(es => fail(es.toString), identity)
            _ <- comments.createThread(user.id, req)
            replyOf = (text: String) =>
              NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).fold(e => fail(e.message), identity))
            r2 = replyOf("second")
            r3 = replyOf("third")
            _ <- comments.reply(user.id, req.id, r2)
            _ <- comments.reply(user.id, req.id, r3)
            first <- sql"SELECT id FROM comment WHERE thread_id = ${req.id.value} ORDER BY seq LIMIT 1"
              .query[UUID]
              .unique
              .transact(xa)
            _ <- comments.deleteComment(user.id, r3.id)
          } yield (first, r2.id, r3.id, req.id)
        }
        .flatMap { case (first, second, third, _) =>
          for {
            h1 <- capture(CommentCommand.run(first.toString)(env))
            h2 <- capture(CommentCommand.run(first.toString)(env))
            h3 <- capture(CommentCommand.run(second.value.toString)(env))
            del <- capture(CommentCommand.run(third.value.toString)(env))
            unk <- capture(CommentCommand.run(UUID.randomUUID().toString)(env))
            upper <- capture(CommentCommand.run(first.toString.toUpperCase)(fakeEnv(vars)))
          } yield {
            assertEquals(h1.code, ExitCode.Success)
            assertEquals(h1.stderr, List(s"comment $first hidden; thread is now visible"))
            assertEquals(h2.code, ExitCode.Success)
            assertEquals(h2.stderr, List(s"comment $first already hidden; thread is visible"))
            assertEquals(h3.code, ExitCode.Success)
            assertEquals(h3.stderr, List(s"comment ${second.value} hidden; thread is now hidden"))
            assertEquals(del.code, ExitCode(3))
            assertEquals(del.stderr, List(s"Comment ${third.value} is deleted and stays deleted"))
            assertEquals(unk.code, ExitCode(4))
            // uppercase canonical form is accepted, like the API's UUID path variable; the comment is already hidden
            assertEquals(upper.code, ExitCode.Success)
            assert(upper.stderr.head.contains("already hidden"), upper.stderr.toString)
            List(h1, h2, h3, del, unk, upper).foreach(o => assertEquals(o.stdout, Nil))
          }
        }
    }
  }

  test("hide: invalid ids exit 2 before config or database access, one stderr line, empty stdout") {
    val bad = List("", "nope", "123", "1-1-1-1-1", "0000000000000000000000000000000000000000", " " + UUID.randomUUID())
    bad.foldLeft(IO.unit) { (acc, raw) =>
      acc *> capture(CommentCommand.run(raw)(fakeEnv(unreachable))).timeout(5.seconds).map { o =>
        assertEquals(o.code, ExitCode(2), raw)
        assertEquals(o.stdout, Nil, raw)
        assertEquals(o.stderr.size, 1, raw)
      }
    }
  }

  test("hide: missing DB_PASSWORD exits 1") {
    capture(CommentCommand.run(UUID.randomUUID().toString)(fakeEnv(Map.empty))).map { o =>
      assertEquals(o.code, ExitCode.Error)
      assertEquals(o.stdout, Nil)
      assertEquals(o.stderr, List("Missing DB_PASSWORD"))
    }
  }

  // ---- seed-e2e

  test("seed-e2e: without E2E_SEED=1 (unset, 0, true, empty, 2) exits 2 before opening the database") {
    val values = List(None, Some("0"), Some("true"), Some(""), Some("2"), Some(" 1"))
    values.foldLeft(IO.unit) { (acc, v) =>
      val vars = unreachable ++ v.map("E2E_SEED" -> _)
      acc *> capture(SeedE2eCommand.run(fakeEnv(vars))).timeout(5.seconds).map { o =>
        assertEquals(o.code, ExitCode(2), v.toString)
        assertEquals(o.stdout, Nil, v.toString)
        assertEquals(o.stderr.size, 1, v.toString)
        assert(o.stderr.head.contains("E2E_SEED=1"))
      }
    }
  }

  test("seed-e2e: exits 2 for a missing flag even without DB config (never reaches config)") {
    capture(SeedE2eCommand.run(fakeEnv(Map.empty))).map(o => assertEquals(o.code, ExitCode(2)))
  }

  test("seed-e2e: flag set but DB_PASSWORD missing exits 1, nothing on stdout") {
    capture(SeedE2eCommand.run(fakeEnv(Map("E2E_SEED" -> "1")))).map { o =>
      assertEquals(o.code, ExitCode.Error)
      assertEquals(o.stdout, Nil)
    }
  }

  test("seed-e2e: exits 3 when users exist, writes nothing, nothing on stdout") {
    freshDb().flatMap { vars =>
      val env = fakeEnv(vars + ("E2E_SEED" -> "1"))
      for {
        first <- capture(SeedE2eCommand.run(env))
        n1 <- userCount(vars)
        second <- capture(SeedE2eCommand.run(env))
        n2 <- userCount(vars)
      } yield {
        assertEquals(first.code, ExitCode.Success, first.stderr.toString)
        assertEquals(n1, 2L)
        assertEquals(second.code, ExitCode(3))
        assertEquals(second.stdout, Nil)
        assertEquals(second.stderr.size, 1)
        assertEquals(n2, 2L)
      }
    }
  }

  test("seed-e2e: exit 0, one line of JSON in the documented shape, secrets only on stdout, credentials work") {
    freshDb().flatMap { vars =>
      capture(SeedE2eCommand.run(fakeEnv(vars + ("E2E_SEED" -> "1")))).flatMap { o =>
        assertEquals(o.code, ExitCode.Success, o.stderr.toString)
        assertEquals(o.stdout.size, 1)
        val tok = "([A-Za-z0-9_-]{43})"
        def user(email: String, name: String) =
          raw"""\{"email":"${java.util.regex.Pattern.quote(email)}","display_name":"${java.util.regex.Pattern
              .quote(name)}","password":"$tok","session":"$tok"\}"""
        val shape =
          raw"""^\{"users":\[${user("alice@e2e.test", "Alice (e2e)")},${user("bob@e2e.test", "Bob (e2e)")}\]\}$$""".r
        val rows = o.stdout.head match {
          case shape(p1, s1, p2, s2) => List(("alice@e2e.test", p1, s1), ("bob@e2e.test", p2, s2))
          case other                 => fail(s"stdout is not the documented JSON: $other")
        }
        val err = o.stderr.mkString(" ")
        rows.foreach { r =>
          assert(!err.contains(r._2))
          assert(!err.contains(r._3))
        }
        assertEquals(o.stderr, List("seeded 2 users"))
        // Credentials work against the committed database.
        genomebrowser.db.Database
          .transactor[IO](genomebrowser.db.DbConfig(vars("DB_URL"), vars("DB_USER"), vars("DB_PASSWORD"), 4))
          .use { xa =>
            for {
              h <- Argon2PasswordHasher.create[IO](Argon2Params.Production)
              clk = IO.pure(Instant.now())
              acc <- AccountService.database[IO](xa, h, clk)
              sess = SessionService.database[IO](xa, clk)
              logins <- rows.traverse(r => acc.logIn(r._1, r._2))
              auth <- rows.traverse(r =>
                SecretToken.from(r._3).fold(e => IO.raiseError(new Exception(e.message)), sess.authenticate)
              )
            } yield {
              assert(logins.forall(_.isInstanceOf[LoginResult.LoggedIn]), logins.toString)
              assertEquals(auth.map(_.map(_.user.email.value)), rows.map(r => Some(r._1)))
            }
          }
      }
    }
  }

  // ---- compose

  test("deploy/compose.yaml does not set E2E_SEED") {
    val candidates = List("../deploy/compose.yaml", "../../deploy/compose.yaml", "deploy/compose.yaml")
    val path = candidates.map(Paths.get(_)).find(Files.exists(_)).getOrElse(fail("compose.yaml not found"))
    val text = new String(Files.readAllBytes(path), "UTF-8")
    assert(!text.contains("E2E_SEED"))
  }
}

object CommentCommandsSuite {
  final case class Out(code: ExitCode, stdout: List[String], stderr: List[String])
}
