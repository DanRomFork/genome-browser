package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.{InviteResult, SignUpResult}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite
import io.circe.Json
import org.http4s.*
import org.http4s.implicits.*
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

/** GET /session: the signed-in user if any, never 401; every exchange validated against openapi.yaml. */
class SessionHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"

  private def get(app: HttpApp[IO], path: String, cookie: Option[String], origin: Option[String] = None) = {
    val base = Request[IO](Method.GET, Uri.unsafeFromString(path))
    val withOrigin = origin.fold(base)(o => base.putHeaders(Header.Raw(ci"Origin", o)))
    val req = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(req).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def newUser(a: TestApp.Accounts, email: String, name: String): IO[SecretToken] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(email).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount.from(token.value, email, name, Pw, acceptTerms = true).fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(_, s) => s
      case other                       => fail(s"$other")
    }

  /** Every session row, as text, so any created, deleted or touched row shows. */
  private def sessionRows(xa: Transactor[IO]): IO[List[String]] =
    sql"SELECT id_hash::text || '|' || created_at::text || '|' || last_used_at::text || '|' || expires_at::text FROM session ORDER BY 1"
      .query[String]
      .to[List]
      .transact(xa)

  private def stack(xa: Transactor[IO]) =
    TestApp.withAccounts(xa, t0).map(a => (a, ContractValidator.validating(a.app)))

  private def assertNoNull(r: AccountsRes): Unit = {
    assert(!r.text.contains("null"), r.text)
    assert(!r.text.contains("user\":null"), r.text)
  }

  dbTest("anonymous: 200 {} with no user key, no null, no Origin needed, no Set-Cookie") { xa =>
    stack(xa).flatMap { case (_, app) =>
      get(app, "/api/v1/session", None).map { r =>
        assertEquals(r.status, Status.Ok)
        assertEquals(r.json, Json.obj())
        assert(r.json.hcursor.downField("user").failed)
        assertNoNull(r)
        assertEquals(r.text.replaceAll("\\s", ""), "{}")
        assert(r.response.contentType.exists(_.mediaType == MediaType.application.json))
        assertEquals(r.headers.get(ci"Set-Cookie"), None)
      }
    }
  }

  dbTest("a signed-in user: 200 {user: ...} equal to GET /me for the same cookie") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a, "ann@example.org", "Ann")
        session <- get(app, "/api/v1/session", Some(s.value))
        me <- get(app, "/api/v1/me", Some(s.value))
      } yield {
        assertEquals(session.status, Status.Ok)
        assertEquals(me.status, Status.Ok)
        assertEquals(session.json, Json.obj("user" -> me.json))
        assertEquals(
          session.json.hcursor.downField("user").focus,
          Some(
            Json.obj(
              "email" -> Json.fromString("ann@example.org"),
              "display_name" -> Json.fromString("Ann"),
              "created_at" -> Json.fromString("2026-12-06T10:00:00Z")
            )
          )
        )
        assertNoNull(session)
        assertEquals(session.headers.get(ci"Set-Cookie"), None)
      }
    }
  }

  dbTest("each user sees only their own account") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        ann <- newUser(a, "ann@example.org", "Ann")
        bob <- newUser(a, "bob@example.org", "Bob")
        rAnn <- get(app, "/api/v1/session", Some(ann.value))
        rBob <- get(app, "/api/v1/session", Some(bob.value))
      } yield {
        assertEquals(rAnn.json.hcursor.downField("user").get[String]("display_name"), Right("Ann"))
        assertEquals(rBob.json.hcursor.downField("user").get[String]("display_name"), Right("Bob"))
      }
    }
  }

  dbTest("garbage, malformed, expired and deleted-account cookies read as anonymous, with no side effects") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        live <- newUser(a, "ann@example.org", "Ann")
        old <- newUser(a, "old@example.org", "Old")
        gone <- newUser(a, "gone@example.org", "Gone")
        au <- a.sessions.authenticate(gone)
        _ <- a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
        // Age the clock past the idle timeout: Ann's and Old's sessions are now expired too.
        _ <- a.clock.update(_.plus(AccountPolicy.SessionIdleTimeout).plus(Duration.ofDays(1)))
        before <- sessionRows(xa)
        r <- List(
          Some("garbage"),
          Some("A" * 43),
          Some(""),
          Some("a b"),
          Some(old.value),
          Some(live.value),
          Some(gone.value)
        ).traverse(c => get(app, "/api/v1/session", c))
        noCookie <- get(app, "/api/v1/session", None)
        after <- sessionRows(xa)
      } yield {
        (noCookie :: r).foreach { x =>
          assertEquals(x.status, Status.Ok, x.text)
          assertEquals(x.json, Json.obj(), x.text)
          assertNoNull(x)
          assertEquals(x.headers.get(ci"Set-Cookie"), None, x.text)
        }
        assertEquals(after, before)
      }
    }
  }

  dbTest("anonymous and garbage requests create no session and leave the table unchanged") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a, "ann@example.org", "Ann")
        before <- sessionRows(xa)
        _ <- get(app, "/api/v1/session", None)
        _ <- get(app, "/api/v1/session", Some("garbage"))
        after <- sessionRows(xa)
        stillWorks <- get(app, "/api/v1/me", Some(s.value))
      } yield {
        assertEquals(after, before)
        assertEquals(stillWorks.status, Status.Ok)
      }
    }
  }

  dbTest("a GET with a foreign Origin is not refused (only writes check Origin)") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a, "ann@example.org", "Ann")
        r <- get(app, "/api/v1/session", Some(s.value), Some("https://evil.example"))
        me <- get(app, "/api/v1/me", Some(s.value), Some("https://evil.example"))
      } yield {
        assertEquals(r.status, Status.Ok)
        assertEquals(me.status, Status.Ok)
      }
    }
  }

  dbTest("a POST to /session is not a documented operation: 405 or 404, never a session") { xa =>
    TestApp.withAccounts(xa, t0).flatMap { a =>
      a.app
        .run(Request[IO](Method.POST, uri"/api/v1/session").putHeaders(Header.Raw(ci"Origin", TestApp.Origin)))
        .map(r => assert(r.status == Status.MethodNotAllowed || r.status == Status.NotFound, r.status.toString))
    }
  }

  dbTest("no other accounts response grew a null (optional fields are omitted)") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a, "ann@example.org", "Ann")
        me <- get(app, "/api/v1/me", Some(s.value))
        login <- app
          .run(
            Request[IO](Method.POST, uri"/api/v1/login")
              .withEntity(
                Json.obj("email" -> Json.fromString("ann@example.org"), "password" -> Json.fromString(Pw)).noSpaces
              )
              .withContentType(headers.`Content-Type`(MediaType.application.json))
              .putHeaders(Header.Raw(ci"Origin", TestApp.Origin))
          )
          .flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
        bad <- app
          .run(
            Request[IO](Method.POST, uri"/api/v1/login")
              .withEntity(
                Json.obj("email" -> Json.fromString("x@example.org"), "password" -> Json.fromString("nope")).noSpaces
              )
              .withContentType(headers.`Content-Type`(MediaType.application.json))
              .putHeaders(Header.Raw(ci"Origin", TestApp.Origin))
          )
          .flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
      } yield {
        List(me, login, bad).foreach(r => assert(!r.text.contains("null"), r.text))
        assertEquals(login.status, Status.Ok)
        assertEquals(bad.status, Status.Unauthorized)
      }
    }
  }
}
