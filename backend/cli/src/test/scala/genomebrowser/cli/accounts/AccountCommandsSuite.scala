package genomebrowser.cli.accounts

import cats.effect.{ExitCode, IO}
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.cli.register.ImportFixtures.TestConsole
import genomebrowser.db.accounts.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite

import java.security.MessageDigest
import java.time.{Duration, Instant}
import scala.concurrent.duration.*

class AccountCommandsSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00.123456Z")
  private val site = SiteUrl.from("https://localhost").get
  private val Link = "^https://localhost/signup#invite=([A-Za-z0-9_-]{43})$".r
  private val ResetLink = "^https://localhost/reset-password#token=([A-Za-z0-9_-]{43})$".r
  private val Exp = "(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ)"

  private def sha(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8")).map(b => f"${b & 0xff}%02x").mkString
  private def hex(b: Array[Byte]): String = b.map(x => f"${x & 0xff}%02x").mkString

  private def admin(xa: Transactor[IO], at: Instant = t0): AdminAccounts[IO] =
    AdminAccounts.database[IO](xa, IO.pure(at))
  private def em(s: String) = EmailAddress.from(s).fold(e => sys.error(e.message), identity)

  private def invite(xa: Transactor[IO], raw: String, at: Instant = t0): IO[(ExitCode, TestConsole)] = {
    val c = new TestConsole
    EmailAddress.from(raw) match {
      case Right(e) => InviteCommand.execute(e, admin(xa, at), site)(c).map(_ -> c)
      case Left(_)  => sys.error("invalid email in test")
    }
  }
  private def reset(xa: Transactor[IO], raw: String, at: Instant = t0): IO[(ExitCode, TestConsole)] = {
    val c = new TestConsole
    ResetLinkCommand.execute(em(raw), admin(xa, at), site)(c).map(_ -> c)
  }
  private def list(xa: Transactor[IO]): IO[(ExitCode, TestConsole)] = {
    val c = new TestConsole
    UserListCommand.execute(admin(xa))(c).map(_ -> c)
  }

  private def signedUp(xa: Transactor[IO], address: String, name: String = "Ann"): IO[User] =
    for {
      r1 <- invite(xa, address)
      (_, c) = r1
      token = c.stdout.head match { case Link(t) => t; case o => fail(o) }
      h <- Argon2PasswordHasher.create[IO](Argon2Params.Fast)
      svc <- AccountService.database[IO](xa, h, IO.pure(t0))
      acct = NewAccount
        .from(token, address, name, "correct horse battery", acceptTerms = true)
        .fold(es => sys.error(es.toString), identity)
      r <- svc.signUp(acct)
    } yield r match {
      case SignUpResult.SignedUp(u, _) => u
      case o                           => fail(s"sign-up: $o")
    }

  // ---- invite create

  dbTest("invite: one stdout line with a 43-char token in the fragment, stderr line, exit 0") { xa =>
    invite(xa, "ann@example.org").map { case (code, c) =>
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout.size, 1)
      assert(Link.matches(c.stdout.head), c.stdout.head)
      assertEquals(c.stderr, List("invite for ann@example.org expires 2026-12-13T10:00:00Z"))
    }
  }

  dbTest("invite: stored hash is SHA-256 of the token, email normalised, expiry 7 days, token not in stderr") { xa =>
    for {
      r2 <- invite(xa, "  Ann@Example.ORG ")
      (code, c) = r2
      token = c.stdout.head match { case Link(t) => t; case o => fail(o) }
      row <- sql"SELECT token_hash, email, created_at, expires_at, used_at IS NULL FROM invite"
        .query[(Array[Byte], String, Instant, Instant, Boolean)]
        .unique
        .transact(xa)
    } yield {
      assertEquals(hex(row._1), sha(token))
      assertEquals(row._2, "ann@example.org")
      assertEquals(row._3, t0)
      assertEquals(row._4, t0.plus(Duration.ofDays(7)))
      assert(row._5)
      assert(c.stderr.forall(!_.contains(token)))
      assertEquals(c.stderr.size, 1)
      assert(c.stderr.head.matches(s"invite for ann@example.org expires $Exp"), c.stderr.head)
      assertEquals(code, ExitCode.Success)
    }
  }

  dbTest("invite: the issued link can be used to sign up") { xa =>
    signedUp(xa, "ann@example.org", "Ann").map { u =>
      assertEquals(u.email.value, "ann@example.org")
    }
  }

  dbTest("invite: an active account's email exits 3, nothing on stdout, nothing stored") { xa =>
    for {
      _ <- signedUp(xa, "ann@example.org")
      before <- sql"SELECT count(*) FROM invite".query[Int].unique.transact(xa)
      r3 <- invite(xa, "ANN@example.org")
      (code, c) = r3
      after <- sql"SELECT count(*) FROM invite".query[Int].unique.transact(xa)
    } yield {
      assertEquals(code, ExitCode(3))
      assertEquals(c.stdout, Nil)
      assertEquals(c.stderr.size, 1)
      assertEquals(after, before)
    }
  }

  dbTest("invite: a deleted user's former email may be invited") { xa =>
    for {
      u <- signedUp(xa, "ann@example.org")
      _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                 status = 'deleted', deleted_at = $t0 WHERE id = ${u.id.value}""".update.run.transact(xa)
      r4 <- invite(xa, "ann@example.org")
      (code, c) = r4
    } yield {
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout.size, 1)
    }
  }

  dbTest("invite: two invites for one address both stay valid and differ") { xa =>
    for {
      r5 <- invite(xa, "ann@example.org")
      (_, a) = r5
      r6 <- invite(xa, "ann@example.org")
      (_, b) = r6
      n <- sql"SELECT count(*) FROM invite".query[Int].unique.transact(xa)
    } yield {
      assertNotEquals(a.stdout, b.stdout)
      assertEquals(n, 2)
    }
  }

  // ---- reset-link create

  dbTest("reset-link: one stdout line, stderr line, exit 0, hash stored, expiry 7 days") { xa =>
    for {
      u <- signedUp(xa, "ann@example.org")
      r7 <- reset(xa, "Ann@example.org", t0.plus(Duration.ofHours(1)))
      (code, c) = r7
      token = c.stdout.head match { case ResetLink(t) => t; case o => fail(o) }
      row <- sql"SELECT token_hash, user_id, expires_at, used_at IS NULL FROM password_reset"
        .query[(Array[Byte], Long, Instant, Boolean)]
        .unique
        .transact(xa)
    } yield {
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout.size, 1)
      assertEquals(c.stderr, List("reset link for ann@example.org expires 2026-12-13T11:00:00Z"))
      assert(c.stderr.forall(!_.contains(token)))
      assertEquals(hex(row._1), sha(token))
      assertEquals(row._2, u.id.value)
      assertEquals(row._3, t0.plus(Duration.ofHours(1)).plus(Duration.ofDays(7)))
      assert(row._4)
    }
  }

  dbTest("reset-link: no active account exits 4, no stdout, nothing stored") { xa =>
    for {
      r8 <- reset(xa, "nobody@example.org")
      (code, c) = r8
      n <- sql"SELECT count(*) FROM password_reset".query[Int].unique.transact(xa)
    } yield {
      assertEquals(code, ExitCode(4))
      assertEquals(c.stdout, Nil)
      assertEquals(c.stderr.size, 1)
      assertEquals(n, 0)
    }
  }

  dbTest("reset-link: a deleted user's email exits 4") { xa =>
    for {
      u <- signedUp(xa, "ann@example.org")
      _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                 status = 'deleted', deleted_at = $t0 WHERE id = ${u.id.value}""".update.run.transact(xa)
      r9 <- reset(xa, "ann@example.org")
      (code, c) = r9
    } yield {
      assertEquals(code, ExitCode(4))
      assertEquals(c.stdout, Nil)
    }
  }

  dbTest("reset-link: a second link removes the first unused one") { xa =>
    for {
      _ <- signedUp(xa, "ann@example.org")
      r10 <- reset(xa, "ann@example.org")
      (_, a) = r10
      r11 <- reset(xa, "ann@example.org")
      (_, b) = r11
      hashes <- sql"SELECT token_hash FROM password_reset".query[Array[Byte]].to[List].transact(xa)
      second = b.stdout.head match { case ResetLink(t) => t; case o => fail(o) }
    } yield {
      assertNotEquals(a.stdout, b.stdout)
      assertEquals(hashes.map(hex), List(sha(second)))
    }
  }

  // ---- user list

  dbTest("user list on a fixture with active and deleted users, exact output") { xa =>
    for {
      ann <- signedUp(xa, "ann@example.org", "Ann Smith")
      bob <- signedUp(xa, "bob@example.org", "Bob")
      cy <- signedUp(xa, "cy@example.org", "Cy")
      _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                 status = 'deleted', deleted_at = $t0 WHERE id = ${bob.id.value}""".update.run.transact(xa)
      _ <- sql"DELETE FROM session WHERE user_id = ${bob.id.value}".update.run.transact(xa)
      _ <- sql"""UPDATE session SET last_used_at = ${Instant.parse("2026-12-08T08:30:45.999Z")},
                 expires_at = ${Instant.parse("2027-01-08T08:30:45.999Z")} WHERE user_id = ${ann.id.value}""".update.run
        .transact(xa)
      // cy never signed in again: remove the sign-up session so "never seen" shows
      _ <- sql"DELETE FROM session WHERE user_id = ${cy.id.value}".update.run.transact(xa)
      r12 <- list(xa)
      (code, c) = r12
    } yield {
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stderr, Nil)
      assertEquals(
        c.stdout,
        List(
          "id\tstatus\temail\tdisplay_name\tcreated_at\tlast_seen_at",
          s"${ann.id.value}\tactive\tann@example.org\tAnn Smith\t2026-12-06T10:00:00Z\t2026-12-08T08:30:45Z",
          s"${bob.id.value}\tdeleted\t-\t-\t2026-12-06T10:00:00Z\t-",
          s"${cy.id.value}\tactive\tcy@example.org\tCy\t2026-12-06T10:00:00Z\t-"
        )
      )
    }
  }

  dbTest("user list always prints the header, even with no users") { xa =>
    list(xa).map { case (code, c) =>
      assertEquals(code, ExitCode.Success)
      assertEquals(c.stdout.headOption, Some("id\tstatus\temail\tdisplay_name\tcreated_at\tlast_seen_at"))
    }
  }

  dbTest("user list never exposes password hashes") { xa =>
    for {
      _ <- signedUp(xa, "ann@example.org")
      r13 <- list(xa)
      (_, c) = r13
    } yield assert(!c.stdout.exists(_.contains("argon2")))
  }
}
