package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

/** POST /me/password and POST /password-reset, every exchange validated against openapi.yaml. */
class PasswordHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Next = "an entirely new passphrase"
  private val Origin = TestApp.Origin
  private val Ann = "ann@example.org"
  private val InvalidLink = "This reset link is invalid or has expired"
  private val IssuedPattern = "^gb_session=([A-Za-z0-9_-]{43});.*$".r

  private def send(
      app: HttpApp[IO],
      path: String,
      body: Option[String],
      origin: Option[String] = Some(Origin),
      cookie: Option[String] = None,
      method: Method = Method.POST
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(path))
    val withBody = body.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = origin.fold(withBody)(o => withBody.putHeaders(Header.Raw(ci"Origin", o)))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def obj(fields: (String, String)*): String =
    Json.obj(fields.map { case (k, v) => k -> Json.fromString(v) }*).noSpaces

  private def change(
      app: HttpApp[IO],
      cookie: Option[String],
      current: String,
      next: String,
      origin: Option[String] = Some(Origin)
  ) =
    send(app, "/api/v1/me/password", Some(obj("current_password" -> current, "new_password" -> next)), origin, cookie)

  private def reset(app: HttpApp[IO], token: String, next: String, origin: Option[String] = Some(Origin)) =
    send(app, "/api/v1/password-reset", Some(obj("reset_token" -> token, "new_password" -> next)), origin)

  private def login(app: HttpApp[IO], email: String, password: String) =
    send(app, "/api/v1/login", Some(obj("email" -> email, "password" -> password)))

  private def me(app: HttpApp[IO], cookie: String) = send(app, "/api/v1/me", None, None, Some(cookie), Method.GET)

  private def sessionOf(r: AccountsRes): String =
    r.cookie.collect { case IssuedPattern(t) => t }.getOrElse(fail(s"no session cookie in ${r.cookie}"))

  private def user(a: TestApp.Accounts, address: String = Ann): IO[(User, SecretToken)] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(address).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount
        .from(token.value, address, "Ann", Pw, acceptTerms = true)
        .fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(u, s) => (u, s)
      case other                       => fail(s"$other")
    }

  private def resetLink(a: TestApp.Accounts, address: String = Ann): IO[IssuedToken] =
    a.admin.createResetLink(EmailAddress.from(address).fold(e => fail(e.message), identity)).map {
      case ResetLinkResult.Issued(i) => i
      case other                     => fail(s"$other")
    }

  private def stack(xa: Transactor[IO]) =
    TestApp.withAccounts(xa, t0).map(a => (a, ContractValidator.validating(a.app)))

  private def failures(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
  private def hashOf(xa: Transactor[IO]): IO[String] =
    sql"SELECT password_hash FROM app_user WHERE email = $Ann".query[String].unique.transact(xa)

  private def policyMessage(pw: String): String =
    NewPassword.from(pw).fold(_.message, _ => fail("policy accepted the password"))

  // ---- change

  dbTest("change 204: no body, no cookie; this session stays, others end; old password 401, new 200") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s1) = us_
        l2 <- login(app, Ann, Pw)
        l3 <- login(app, Ann, Pw)
        keep = sessionOf(l2)
        r <- change(app, Some(keep), Pw, Next)
        mine <- me(app, keep)
        first <- me(app, s1.value)
        third <- me(app, sessionOf(l3))
        old <- login(app, Ann, Pw)
        fresh <- login(app, Ann, Next)
      } yield {
        assertEquals(r.status, Status.NoContent)
        assertEquals(r.text, "")
        assertEquals(r.headers.get(ci"Set-Cookie"), None)
        assertEquals((mine.status, first.status, third.status), (Status.Ok, Status.Unauthorized, Status.Unauthorized))
        assertEquals(old.status, Status.Unauthorized)
        assertEquals(fresh.status, Status.Ok)
      }
    }
  }

  dbTest("change 204 also kills an outstanding reset link and clears the email's failures") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        tok <- resetLink(a)
        _ <- login(app, Ann, "wrong password here")
        _ <- login(app, Ann, "wrong password here")
        r <- change(app, Some(s.value), Pw, Next)
        rows <- failures(xa)
        used <- reset(app, tok.token.value, "yet another passphrase")
      } yield {
        assertEquals(r.status, Status.NoContent)
        assertEquals(rows, 0L)
        assertEquals(used.status, Status.BadRequest)
        assertEquals(used.message, InvalidLink)
      }
    }
  }

  dbTest("change 401 without a session, with a garbage cookie or an expired one: 'Not signed in'") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        none <- change(app, None, Pw, Next)
        garbage <- change(app, Some("garbage"), Pw, Next)
        _ <- a.clock.set(t0.plus(Duration.ofDays(31)))
        expired <- change(app, Some(s.value), Pw, Next)
        rows <- failures(xa)
      } yield {
        List(none, garbage, expired).foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
        }
        assertEquals(rows, 0L)
      }
    }
  }

  dbTest("change 401 for a session whose user is gone by the time of the write (NotSignedIn)") { xa =>
    val u = User(UserId(1), EmailAddress.from(Ann).toOption.get, DisplayName.from("Ann").toOption.get, t0)
    val sessions = new SessionService[IO] {
      def authenticate(token: SecretToken): IO[Option[AuthenticatedUser]] =
        IO.pure(Some(AuthenticatedUser(u, token.hash)))
      def end(session: TokenHash): IO[Unit] = IO.unit
    }
    val accounts = new AccountService[IO] {
      def signUp(account: NewAccount): IO[SignUpResult] = IO.pure(SignUpResult.InvalidInvite)
      def logIn(email: String, password: String): IO[LoginResult] = IO.pure(LoginResult.InvalidCredentials)
      def changePassword(who: AuthenticatedUser, current: String, next: NewPassword): IO[ChangePasswordResult] =
        IO.pure(ChangePasswordResult.NotSignedIn)
      def resetPassword(token: SecretToken, next: NewPassword): IO[ResetPasswordResult] =
        IO.pure(ResetPasswordResult.InvalidToken)
      def deleteAccount(who: AuthenticatedUser, password: String): IO[DeleteAccountResult] =
        IO.pure(DeleteAccountResult.NotSignedIn)
    }
    val app = ContractValidator.validating(
      TestApp.httpApp(
        TestApp.health(genomebrowser.db.HealthCheck.database(xa)),
        genomebrowser.db.catalog.CatalogRepository.database(xa),
        accounts,
        sessions
      )
    )
    SecretTokens.generate[IO].flatMap(t => change(app, Some(t.value), Pw, Next)).map { r =>
      assertEquals(r.status, Status.Unauthorized)
      assertEquals(r.code, "unauthenticated")
      assertEquals(r.message, "Not signed in")
    }
  }

  dbTest(
    "change 400: weak new password gives the AccountError message and records nothing, even with a wrong current"
  ) { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        before <- hashOf(xa)
        short <- change(app, Some(s.value), Pw, "too short")
        shortWrong <- change(app, Some(s.value), "wrong password here", "too short")
        long <- change(app, Some(s.value), Pw, "x" * 257)
        rows <- failures(xa)
        after <- hashOf(xa)
        still <- login(app, Ann, Pw)
      } yield {
        List(short, shortWrong).foreach { r =>
          assertEquals(r.status, Status.BadRequest)
          assertEquals(r.code, "invalid_request")
          assertEquals(r.message, policyMessage("too short"))
        }
        assertEquals(long.status, Status.BadRequest)
        assertEquals(long.message, policyMessage("x" * 257))
        assertEquals(rows, 0L)
        assertEquals(before, after)
        assertEquals(still.status, Status.Ok)
      }
    }
  }

  dbTest("change 400: malformed JSON and missing fields") { xa =>
    stack(xa).flatMap { case (a, _) =>
      val app = a.app // deliberately off-contract request bodies
      for {
        us_ <- user(a)
        (_, s) = us_
        bad <- send(app, "/api/v1/me/password", Some("{nope"), cookie = Some(s.value))
        missing <- send(app, "/api/v1/me/password", Some(obj("current_password" -> Pw)), cookie = Some(s.value))
      } yield List(bad, missing).foreach { r =>
        assertEquals(r.status, Status.BadRequest)
        assertEquals(r.code, "invalid_request")
      }
    }
  }

  dbTest("change 403: wrong current password, exact message, counted toward the login limit, nothing changed") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        other <- login(app, Ann, Pw)
        before <- hashOf(xa)
        r <- change(app, Some(s.value), "wrong password here", Next)
        rows <- failures(xa)
        after <- hashOf(xa)
        otherStill <- me(app, sessionOf(other))
      } yield {
        assertEquals(r.status, Status.Forbidden)
        assertEquals(r.code, "forbidden")
        assertEquals(r.message, "Current password is incorrect")
        assertEquals(r.headers.get(ci"Set-Cookie"), None)
        assertEquals(rows, 1L)
        assertEquals(before, after)
        assertEquals(otherStill.status, Status.Ok)
      }
    }
  }

  dbTest("change 403 for a current password over 1024 units; it counts as a failure") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        r <- change(app, Some(s.value), "p" * 1024, Next)
        rows <- failures(xa)
      } yield {
        assertEquals(r.status, Status.Forbidden)
        assertEquals(r.message, "Current password is incorrect")
        assertEquals(rows, 1L)
      }
    }
  }

  dbTest(
    "change 429 after five failures: rate_limited, integer Retry-After >= 1, even for the right password, no hash change"
  ) { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        _ <- List.fill(3)(()).traverse_(_ => change(app, Some(s.value), "wrong password here", Next))
        _ <- List.fill(2)(()).traverse_(_ => login(app, Ann, "wrong password here"))
        before <- hashOf(xa)
        r <- change(app, Some(s.value), Pw, Next)
        l <- login(app, Ann, Pw)
        rows <- failures(xa)
        after <- hashOf(xa)
      } yield {
        assertEquals(r.status, Status.TooManyRequests)
        assertEquals(r.code, "rate_limited")
        val ra = r.headers.get(ci"Retry-After").map(_.head.value).getOrElse(fail("no Retry-After"))
        assert(ra.toLongOption.exists(_ >= 1), ra)
        assertEquals(l.status, Status.TooManyRequests)
        assertEquals(rows, 5L)
        assertEquals(before, after)
      }
    }
  }

  dbTest("change 403 Origin: missing, null, other host and http variant; nothing recorded or changed") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        before <- hashOf(xa)
        rs <- List(None, Some("null"), Some("https://evil.example"), Some("http://localhost"))
          .traverse(o => change(app, Some(s.value), Pw, Next, o))
        rows <- failures(xa)
        after <- hashOf(xa)
      } yield {
        rs.foreach { r =>
          assertEquals(r.status, Status.Forbidden)
          assertEquals(r.code, "forbidden")
          assertEquals(r.message, "Origin not allowed")
        }
        assertEquals(rows, 0L)
        assertEquals(before, after)
      }
    }
  }

  // ---- reset

  dbTest("reset 204: no body, no cookie; every session ends; old password 401, new 200") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s1) = us_
        l2 <- login(app, Ann, Pw)
        tok <- resetLink(a)
        r <- reset(app, tok.token.value, Next)
        m1 <- me(app, s1.value)
        m2 <- me(app, sessionOf(l2))
        old <- login(app, Ann, Pw)
        fresh <- login(app, Ann, Next)
      } yield {
        assertEquals(r.status, Status.NoContent)
        assertEquals(r.text, "")
        assertEquals(r.headers.get(ci"Set-Cookie"), None)
        assertEquals((m1.status, m2.status), (Status.Unauthorized, Status.Unauthorized))
        assertEquals(old.status, Status.Unauthorized)
        assertEquals(fresh.status, Status.Ok)
      }
    }
  }

  dbTest("reset needs no session and clears a throttled account's failures") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- user(a)
        tok <- resetLink(a)
        _ <- List.fill(5)(()).traverse_(_ => login(app, Ann, "wrong password here"))
        blocked <- login(app, Ann, Pw)
        r <- reset(app, tok.token.value, Next)
        ok <- login(app, Ann, Next)
      } yield {
        assertEquals(blocked.status, Status.TooManyRequests)
        assertEquals(r.status, Status.NoContent)
        assertEquals(ok.status, Status.Ok)
      }
    }
  }

  dbTest("reset 400: bad format, unknown, used, expired and deleted-user tokens all give one identical response") {
    xa =>
      stack(xa).flatMap { case (a, app) =>
        for {
          _ <- user(a)
          _ <- user(a, "bob@example.org")
          used <- resetLink(a)
          ok <- reset(app, used.token.value, Next)
          expired <- resetLink(a, "bob@example.org")
          _ <- a.clock.set(expired.expiresAt)
          exp <- reset(app, expired.token.value, Next)
          _ <- a.clock.set(t0)
          _ <- user(a, "cat@example.org")
          gone <- resetLink(a, "cat@example.org")
          _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = $t0 WHERE email = 'cat@example.org'""".update.run.transact(xa)
          deleted <- reset(app, gone.token.value, Next)
          reuse <- reset(app, used.token.value, Next)
          unknown <- SecretTokens.generate[IO].flatMap(t => reset(app, t.value, Next))
          formats <- List("", "short", "a" * 42, "a" * 44, "a" * 64, "!" * 43, "a" * 42 + "=", " " + "a" * 42)
            .traverse(t => reset(app, t, Next))
        } yield {
          assertEquals(ok.status, Status.NoContent)
          val all = List(exp, deleted, reuse, unknown) ++ formats
          all.foreach { r =>
            assertEquals(r.status, Status.BadRequest)
            assertEquals(r.code, "invalid_request")
            assertEquals(r.message, InvalidLink)
          }
          assertEquals(all.map(_.text).distinct.size, 1, "bodies must be byte-identical")
        }
      }
  }

  dbTest("reset expiry boundary over HTTP: one microsecond before expires_at works, at expires_at does not") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- user(a)
        tok <- resetLink(a)
        _ <- a.clock.set(tok.expiresAt)
        at <- reset(app, tok.token.value, Next)
        _ <- a.clock.set(tok.expiresAt.minusNanos(1000))
        before <- reset(app, tok.token.value, Next)
      } yield {
        assertEquals(at.status, Status.BadRequest)
        assertEquals(before.status, Status.NoContent)
      }
    }
  }

  dbTest("reset 400: weak password gives the AccountError message and the token is not consumed") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- user(a)
        tok <- resetLink(a)
        weak <- reset(app, tok.token.value, "too short")
        long <- reset(app, tok.token.value, "x" * 257)
        hashBefore <- hashOf(xa)
        ok <- reset(app, tok.token.value, Next)
        login <- login(app, Ann, Next)
      } yield {
        assertEquals(weak.status, Status.BadRequest)
        assertEquals(weak.code, "invalid_request")
        assertEquals(weak.message, policyMessage("too short"))
        assertEquals(long.message, policyMessage("x" * 257))
        assert(hashBefore.nonEmpty)
        assertEquals(ok.status, Status.NoContent)
        assertEquals(login.status, Status.Ok)
      }
    }
  }

  dbTest("reset with a bad token format and a weak password reports the token, not the password") { xa =>
    stack(xa).flatMap { case (_, app) =>
      reset(app, "nope", "short").map { r =>
        assertEquals(r.status, Status.BadRequest)
        assertEquals(r.message, InvalidLink)
      }
    }
  }

  dbTest("reset 400: malformed JSON and missing fields") { xa =>
    stack(xa).flatMap { case (a, _) =>
      val app = a.app // deliberately off-contract request bodies
      for {
        bad <- send(app, "/api/v1/password-reset", Some("{nope"))
        missing <- send(app, "/api/v1/password-reset", Some(obj("new_password" -> Next)))
      } yield List(bad, missing).foreach(r => assertEquals(r.status, Status.BadRequest))
    }
  }

  dbTest("reset 403 Origin: missing, null, other host; the token stays usable") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- user(a)
        tok <- resetLink(a)
        rs <- List(None, Some("null"), Some("https://evil.example"))
          .traverse(o => reset(app, tok.token.value, Next, o))
        ok <- reset(app, tok.token.value, Next)
      } yield {
        rs.foreach { r =>
          assertEquals(r.status, Status.Forbidden)
          assertEquals(r.message, "Origin not allowed")
        }
        assertEquals(ok.status, Status.NoContent)
      }
    }
  }
}
