package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.{InviteResult, SecretTokens}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.http4s.implicits.*
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

class SignUpHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val IssuedPattern =
    "^gb_session=([A-Za-z0-9_-]{43}); Max-Age=34560000; Path=/api; SameSite=Lax; Secure; HttpOnly$".r
  private val BadInvite = "This invite link is invalid or has expired"

  private def post(
      app: HttpApp[IO],
      body: String,
      origin: Option[String] = Some(TestApp.Origin)
  ): IO[AccountsRes] = {
    val base = Request[IO](Method.POST, uri"/api/v1/signup")
      .withEntity(body)
      .withContentType(`Content-Type`(MediaType.application.json))
    val req = origin.fold(base)(o => base.putHeaders(Header.Raw(ci"Origin", o)))
    app.run(req).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def body(
      token: String,
      email: String = "ann@example.org",
      name: String = "Ann",
      password: String = Pw,
      terms: Boolean = true
  ): String =
    Json
      .obj(
        "invite_token" -> Json.fromString(token),
        "email" -> Json.fromString(email),
        "display_name" -> Json.fromString(name),
        "password" -> Json.fromString(password),
        "accept_terms" -> Json.fromBoolean(terms)
      )
      .noSpaces

  private def invite(a: TestApp.Accounts, email: String): IO[SecretToken] =
    a.admin.createInvite(EmailAddress.from(email).fold(e => fail(e.message), identity)).map {
      case InviteResult.Issued(i)  => i.token
      case InviteResult.EmailInUse => fail("in use")
    }

  private def n(xa: Transactor[IO], table: String): IO[Long] =
    (fr"SELECT count(*) FROM " ++ doobie.Fragment.const(table)).query[Long].unique.transact(xa)

  private def unusedInvites(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM invite WHERE used_at IS NULL AND used_by IS NULL".query[Long].unique.transact(xa)

  private def stack(xa: Transactor[IO]) =
    TestApp.withAccounts(xa, t0).map(a => (a, ContractValidator.validating(a.app)))

  private def assertNothingCreated(xa: Transactor[IO], users: Long = 0, invitesUnused: Long = 1): IO[Unit] =
    for {
      u <- n(xa, "app_user")
      s <- n(xa, "session")
      i <- unusedInvites(xa)
    } yield {
      assertEquals(u, users)
      assertEquals(s, 0L)
      assertEquals(i, invitesUnused)
    }

  dbTest("201: exact cookie and Me; normalised email, NFC stripped name; invite used; /me and login work") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "researcher@example.org")
        r <- post(app, body(tok.value, " Researcher@Example.ORG ", "  Café  ", "my new password!"))
        cookie = r.cookie.getOrElse(fail("no cookie"))
        session = cookie match {
          case IssuedPattern(t) => t
          case other            => fail(s"bad cookie $other")
        }
        me <- app.run(
          Request[IO](Method.GET, uri"/api/v1/me").putHeaders(Header.Raw(ci"Cookie", s"gb_session=$session"))
        )
        meText <- me.bodyText.compile.string
        login <- app.run(
          Request[IO](Method.POST, uri"/api/v1/login")
            .withEntity("""{"email":"researcher@example.org","password":"my new password!"}""")
            .withContentType(`Content-Type`(MediaType.application.json))
            .putHeaders(Header.Raw(ci"Origin", TestApp.Origin))
        )
        row <-
          sql"SELECT u.email, u.display_name, i.used_by = u.id, i.used_at, u.terms_version FROM invite i, app_user u"
            .query[(String, String, Boolean, Option[Instant], String)]
            .unique
            .transact(xa)
      } yield {
        assertEquals(r.status, Status.Created)
        assertEquals(
          r.json,
          Json.obj(
            "email" -> Json.fromString("researcher@example.org"),
            "display_name" -> Json.fromString("Café"),
            "created_at" -> Json.fromString("2026-12-06T10:00:00Z")
          )
        )
        assertEquals(me.status, Status.Ok)
        assertEquals(io.circe.jawn.parse(meText).toOption.get, r.json)
        assertEquals(login.status, Status.Ok)
        assertEquals(row._1, "researcher@example.org")
        assertEquals(row._2, "Café")
        assert(row._3)
        assertEquals(row._4, Some(t0))
        assertEquals(row._5, Terms.CurrentVersion)
      }
    }
  }

  dbTest("terms false is 400 with the terms message; terms missing is 400; nothing created") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "ann@example.org")
        r1 <- post(app, body(tok.value, terms = false))
        // Off-contract request (a required field is missing), so it goes to the plain app.
        r2 <- post(
          a.app,
          """{"invite_token":"%s","email":"ann@example.org","display_name":"Ann","password":"%s"}"""
            .format(tok.value, Pw)
        )
        _ <- assertNothingCreated(xa)
      } yield {
        assertEquals(r1.status, Status.BadRequest)
        assertEquals(r1.code, "invalid_request")
        assertEquals(r1.message, AccountError.TermsNotAccepted.message)
        assertEquals(r2.status, Status.BadRequest)
      }
    }
  }

  dbTest("each invalid field gives its AccountError message") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "ann@example.org")
        email <- post(app, body(tok.value, email = "no-at-sign"))
        name <- post(app, body(tok.value, name = "   "))
        ctrl <- post(app, body(tok.value, name = "a\nb"))
        short <- post(app, body(tok.value, password = "short"))
        long <- post(app, body(tok.value, password = "x" * 257))
        _ <- assertNothingCreated(xa)
      } yield {
        List(email, name, ctrl, short, long).foreach(r => assertEquals(r.status, Status.BadRequest))
        assertEquals(email.message, AccountError.InvalidEmail.message)
        assertEquals(Some(name.message), DisplayName.from("   ").left.toOption.map(_.message))
        assertEquals(Some(ctrl.message), DisplayName.from("a\nb").left.toOption.map(_.message))
        assertEquals(short.message, AccountError.PasswordTooShort.message)
        assertEquals(long.message, AccountError.PasswordTooLong.message)
      }
    }
  }

  dbTest("several invalid fields: all messages joined in stable order") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "ann@example.org")
        b = body(tok.value, email = "bad", name = "", password = "short", terms = false)
        r1 <- post(app, b)
        r2 <- post(app, b)
        _ <- assertNothingCreated(xa)
      } yield {
        val expected = List(
          Some(AccountError.InvalidEmail.message),
          DisplayName.from("").left.toOption.map(_.message),
          Some(AccountError.PasswordTooShort.message),
          Some(AccountError.TermsNotAccepted.message)
        ).flatten.mkString("; ")
        assertEquals(r1.status, Status.BadRequest)
        assertEquals(r1.message, expected)
        assertEquals(r2.text, r1.text)
      }
    }
  }

  dbTest("a malformed invite token wins over other field errors and uses the invite message") { xa =>
    stack(xa).flatMap { case (_, app) =>
      post(app, body("short", email = "bad", terms = false)).map { r =>
        assertEquals(r.status, Status.BadRequest)
        assertEquals(r.message, BadInvite)
      }
    }
  }

  dbTest("malformed, unknown, used and expired invites give byte-identical 400s") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        used <- invite(a, "used@example.org")
        _ <- post(app, body(used.value, "used@example.org")).map(r => assertEquals(r.status, Status.Created))
        expired <- invite(a, "late@example.org")
        _ <- a.clock.update(_.plus(Duration.ofDays(8)))
        unknown <- SecretTokens.generate[IO]
        malformed <- post(app, body("not-a-token", "late@example.org"))
        un <- post(app, body(unknown.value, "late@example.org"))
        us <- post(app, body(used.value, "used@example.org"))
        ex <- post(app, body(expired.value, "late@example.org"))
        users <- n(xa, "app_user")
        unusedInv <- unusedInvites(xa)
      } yield {
        List(malformed, un, us, ex).foreach { r =>
          assertEquals(r.status, Status.BadRequest)
          assertEquals(r.message, BadInvite)
          assertEquals(r.code, "invalid_request")
        }
        assertEquals(un.text, malformed.text)
        assertEquals(us.text, malformed.text)
        assertEquals(ex.text, malformed.text)
        assertEquals(users, 1L)
        assertEquals(unusedInv, 1L) // the expired one stays unused
      }
    }
  }

  dbTest("email different from the invite: 400 mismatch, invite stays usable") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "ann@example.org")
        bad <- post(app, body(tok.value, "other@example.org"))
        _ <- assertNothingCreated(xa)
        ok <- post(app, body(tok.value, " ANN@example.org"))
      } yield {
        assertEquals(bad.status, Status.BadRequest)
        assertEquals(bad.message, "This invite was issued for a different email address")
        assertEquals(ok.status, Status.Created)
      }
    }
  }

  dbTest("existing account for the invited email: 409 conflict and invite stays unused") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        first <- invite(a, "ann@example.org")
        _ <- post(app, body(first.value)).map(r => assertEquals(r.status, Status.Created))
        // A second invite for an email that registered meanwhile (issued before the first sign-up).
        second = SecretToken.fromBytes(Array.fill[Byte](32)(7))
        _ <- sql"""INSERT INTO invite (token_hash, email, created_at, expires_at)
                   VALUES (${second.hash.unsafeArray}, 'ann@example.org', ${t0}, ${t0.plus(
            Duration.ofDays(7)
          )})""".update.run.transact(xa)
        r <- post(app, body(second.value))
        users <- n(xa, "app_user")
        sessions <- n(xa, "session")
        unusedInv <- unusedInvites(xa)
      } yield {
        assertEquals(r.status, Status.Conflict)
        assertEquals(r.code, "conflict")
        assertEquals(r.message, "An account with this email address already exists")
        assertEquals(users, 1L)
        assertEquals(sessions, 1L)
        assertEquals(unusedInv, 1L)
      }
    }
  }

  dbTest("missing, wrong, null and http Origin: 403 and no account created") { xa =>
    stack(xa).flatMap { case (a, _) =>
      // Contract-validated: the Origin 403 is documented for this operation.
      val app = ContractValidator.validating(a.app)
      for {
        tok <- invite(a, "ann@example.org")
        rs <- List(None, Some("null"), Some("https://evil.example"), Some("http://localhost")).traverse { o =>
          post(app, body(tok.value), o)
        }
        _ <- assertNothingCreated(xa)
      } yield rs.foreach { r =>
        assertEquals(r.status, Status.Forbidden)
        assertEquals(r.code, "forbidden")
        assertEquals(r.message, "Origin not allowed")
      }
    }
  }

  dbTest("wrong-shape JSON is 400 and nothing is created") { xa =>
    stack(xa).flatMap { case (a, _) =>
      for {
        tok <- invite(a, "ann@example.org")
        plain = a.app
        bodies = List(
          "not json",
          "[]",
          "{}",
          """{"invite_token":1,"email":"a@b.c","display_name":"x","password":"p","accept_terms":true}""",
          body(tok.value).replace("true", "\"true\"")
        )
        rs <- bodies.traverse(b => post(plain, b))
        _ <- assertNothingCreated(xa)
      } yield rs.foreach { r =>
        assertEquals(r.status, Status.BadRequest)
        assertEquals(r.code, "invalid_request")
      }
    }
  }

  dbTest("a failed sign-up does not consume the invite; a later valid one succeeds") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        tok <- invite(a, "ann@example.org")
        _ <- post(app, body(tok.value, password = "short"))
        ok <- post(app, body(tok.value))
        again <- post(app, body(tok.value))
      } yield {
        assertEquals(ok.status, Status.Created)
        assertEquals(again.status, Status.BadRequest)
        assertEquals(again.message, BadInvite)
      }
    }
  }

  // Deliberate: request decoding ignores unknown JSON properties (guardrail's decoders are lenient). The closed
  // schemas are enforced on responses and, in tests, by ContractValidator on requests, so this goes through the
  // plain app. Pinned so a change in behaviour is noticed.
  dbTest("unknown extra JSON properties are ignored on /signup and /login") { xa =>
    TestApp.withAccounts(xa, t0).flatMap { a =>
      for {
        tok <- invite(a, "ann@example.org")
        withExtra = (j: String) => j.dropRight(1) + ""","unknown":"x"}"""
        signUp <- post(a.app, withExtra(body(tok.value)))
        login <- a.app.run(
          Request[IO](Method.POST, uri"/api/v1/login")
            .withEntity(withExtra(s"""{"email":"ann@example.org","password":"$Pw"}"""))
            .withContentType(`Content-Type`(MediaType.application.json))
            .putHeaders(Header.Raw(ci"Origin", TestApp.Origin))
        )
      } yield {
        assertEquals(signUp.status, Status.Created)
        assertEquals(login.status, Status.Ok)
      }
    }
  }
}
