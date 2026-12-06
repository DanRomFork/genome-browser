package genomebrowser.cli.accounts

import cats.effect.{ExitCode, IO}
import genomebrowser.cli.register.ImportFixtures.fakeEnv
import genomebrowser.testkit.DatabaseSuite

import java.io.{ByteArrayOutputStream, PrintStream}
import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

object AccountCommandsRunSuite {
  final case class Out(code: ExitCode, stdout: List[String], stderr: List[String])
}

/** The `run` entry points: real console, real environment parsing, committing database. */
class AccountCommandsRunSuite extends DatabaseSuite {
  import AccountCommandsRunSuite.Out

  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def capture(io: IO[ExitCode]): IO[Out] = IO.defer {
    val (oo, oe) = (System.out, System.err)
    val (bo, be) = (new ByteArrayOutputStream(), new ByteArrayOutputStream())
    IO(System.setOut(new PrintStream(bo, true, "UTF-8"))) *> IO(System.setErr(new PrintStream(be, true, "UTF-8"))) *>
      io.guarantee(IO(System.setOut(oo)) *> IO(System.setErr(oe))).map { code =>
        Out(code, bo.toString("UTF-8").linesIterator.toList, be.toString("UTF-8").linesIterator.toList)
      }
  }

  private val unreachable = Map("DB_URL" -> "jdbc:postgresql://localhost:1/x", "DB_USER" -> "u", "DB_PASSWORD" -> "p")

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

  test("invite: missing DB_PASSWORD exits 1 with the message, nothing on stdout") {
    capture(InviteCommand.run("a@example.org")(fakeEnv(Map.empty))).map { o =>
      assertEquals(o.code, ExitCode.Error)
      assertEquals(o.stdout, Nil)
      assertEquals(o.stderr, List("Missing DB_PASSWORD"))
    }
  }

  test("invite: invalid email exits 2 before touching config or the database") {
    capture(InviteCommand.run("not-an-email")(fakeEnv(Map.empty))).map { o =>
      assertEquals(o.code, ExitCode(2))
      assertEquals(o.stdout, Nil)
      assertEquals(o.stderr.size, 1)
    }
  }

  test("reset-link: invalid email exits 2") {
    capture(ResetLinkCommand.run("a b@example.org")(fakeEnv(Map.empty))).map { o =>
      assertEquals(o.code, ExitCode(2))
      assertEquals(o.stdout, Nil)
    }
  }

  test("invalid SITE_URL exits 1 with a message naming it, before any database access") {
    val env = fakeEnv(unreachable + ("SITE_URL" -> "https://localhost/"))
    List(
      "invite" -> InviteCommand.run("a@example.org")(env),
      "reset-link" -> ResetLinkCommand.run("a@example.org")(env)
    ).foldLeft(IO.unit) { case (acc, (name, io)) =>
      acc *> capture(io).timeout(3.seconds).map { o =>
        assertEquals(o.code, ExitCode.Error, name)
        assertEquals(o.stdout, Nil, name)
        assertEquals(o.stderr, List("Invalid SITE_URL: 'https://localhost/'"), name)
      }
    }
  }

  test("unreachable database exits 1 with one stderr line and nothing on stdout (all three commands)") {
    val env = fakeEnv(unreachable)
    List(InviteCommand.run("a@example.org")(env), ResetLinkCommand.run("a@example.org")(env), UserListCommand.run(env))
      .foldLeft(IO.unit) { (acc, io) =>
        acc *> capture(io).map { o =>
          assertEquals(o.code, ExitCode.Error)
          assertEquals(o.stdout, Nil)
          assertEquals(o.stderr.size, 1)
          assert(o.stderr.head.nonEmpty)
          assert(!o.stderr.head.contains("p@"))
        }
      }
  }

  test("user list does not need SITE_URL and runs against a fresh database (committing)") {
    freshDb().flatMap { env =>
      capture(UserListCommand.run(fakeEnv(env + ("SITE_URL" -> "garbage")))).map { o =>
        assertEquals(o.code, ExitCode.Success)
        assertEquals(o.stdout, List("id\tstatus\temail\tdisplay_name\tcreated_at\tlast_seen_at"))
        assertEquals(o.stderr, Nil)
      }
    }
  }

  test("invite then reset-link then user list through run, on one fresh database") {
    freshDb().flatMap { env =>
      val e = fakeEnv(env + ("SITE_URL" -> "http://localhost:5173"))
      for {
        inv <- capture(InviteCommand.run(" Ann@Example.org ")(e))
        noUser <- capture(ResetLinkCommand.run("ann@example.org")(e))
        again <- capture(InviteCommand.run("ann@example.org")(e))
        list <- capture(UserListCommand.run(e))
      } yield {
        assertEquals(inv.code, ExitCode.Success)
        assertEquals(inv.stdout.size, 1)
        assert(inv.stdout.head.matches("^http://localhost:5173/signup#invite=[A-Za-z0-9_-]{43}$"), inv.stdout.head)
        assert(inv.stderr.exists(_.startsWith("invite for ann@example.org expires ")), inv.stderr.toString)
        assert(inv.stderr.forall(l => !inv.stdout.head.endsWith(l.takeRight(43))))
        assertEquals(noUser.code, ExitCode(4))
        assertEquals(again.code, ExitCode.Success)
        assertEquals(list.code, ExitCode.Success)
        assertEquals(list.stdout.size, 1)
      }
    }
  }
}
