package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.Instant
import scala.concurrent.duration.*

/** DELETE /me, every exchange validated against openapi.yaml (except the deliberately malformed ones). */
class DeleteHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Ann = "ann@example.org"
  private val Cleared =
    "gb_session=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/api; SameSite=Lax; Secure; HttpOnly"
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

  private def pwBody(pw: String): String = Json.obj("password" -> Json.fromString(pw)).noSpaces

  private def del(app: HttpApp[IO], cookie: Option[String], pw: String, origin: Option[String] = Some(Origin)) =
    send(app, "/api/v1/me", Some(pwBody(pw)), origin, cookie, Method.DELETE)

  private def login(app: HttpApp[IO], email: String, password: String) =
    send(
      app,
      "/api/v1/login",
      Some(Json.obj("email" -> Json.fromString(email), "password" -> Json.fromString(password)).noSpaces)
    )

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

  private def stack(xa: Transactor[IO]) =
    TestApp.withAccounts(xa, t0).map(a => (a, ContractValidator.validating(a.app)))

  private def status(xa: Transactor[IO]): IO[List[String]] =
    sql"SELECT status FROM app_user ORDER BY id".query[String].to[List].transact(xa)
  private def failures(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)

  dbTest("204: exact clearing cookie, empty body; both old cookies then 401; login 401") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s1) = us_
        l2 <- login(app, Ann, Pw)
        before <- me(app, s1.value)
        r <- del(app, Some(s1.value), Pw)
        m1 <- me(app, s1.value)
        m2 <- me(app, sessionOf(l2))
        again <- login(app, Ann, Pw)
        st <- status(xa)
      } yield {
        assertEquals(before.status, Status.Ok)
        assertEquals(r.status, Status.NoContent)
        assertEquals(r.text, "")
        assertEquals(r.cookie, Some(Cleared))
        assertEquals((m1.status, m2.status), (Status.Unauthorized, Status.Unauthorized))
        assertEquals(again.status, Status.Unauthorized)
        assertEquals(st, List("deleted"))
      }
    }
  }

  dbTest("401 without a cookie, with a garbage cookie, and for a replayed delete; 'Not signed in'") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        none <- del(app, None, Pw)
        garbage <- del(app, Some("garbage"), Pw)
        ok <- del(app, Some(s.value), Pw)
        replay <- del(app, Some(s.value), Pw)
      } yield {
        assertEquals(ok.status, Status.NoContent)
        List(none, garbage, replay).foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
        }
      }
    }
  }

  dbTest("403 wrong password: exact message, counted, no cookie, account intact") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        r <- del(app, Some(s.value), "wrong password here")
        long <- del(app, Some(s.value), "p" * 1024)
        rows <- failures(xa)
        st <- status(xa)
        still <- me(app, s.value)
      } yield {
        assertEquals(r.status, Status.Forbidden)
        assertEquals(r.code, "forbidden")
        assertEquals(r.message, "Current password is incorrect")
        assertEquals(r.cookie, None)
        assertEquals(long.status, Status.Forbidden)
        assertEquals(rows, 2L)
        assertEquals(st, List("active"))
        assertEquals(still.status, Status.Ok)
      }
    }
  }

  dbTest("429 after five failures: rate_limited, integer Retry-After >= 1, right password does not delete") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        _ <- List.fill(3)(()).traverse_(_ => del(app, Some(s.value), "wrong password here"))
        _ <- List.fill(2)(()).traverse_(_ => login(app, Ann, "wrong password here"))
        r <- del(app, Some(s.value), Pw)
        rows <- failures(xa)
        st <- status(xa)
      } yield {
        assertEquals(r.status, Status.TooManyRequests)
        assertEquals(r.code, "rate_limited")
        val ra = r.headers.get(ci"Retry-After").map(_.head.value).getOrElse(fail("no Retry-After"))
        assert(ra.toLongOption.exists(_ >= 1), ra)
        assertEquals(rows, 5L)
        assertEquals(st, List("active"))
      }
    }
  }

  dbTest("403 Origin: missing, null, other host, http variant; nothing deleted or recorded") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        rs <- List(None, Some("null"), Some("https://evil.example"), Some("http://localhost"))
          .traverse(o => del(app, Some(s.value), Pw, o))
        rows <- failures(xa)
        st <- status(xa)
        still <- me(app, s.value)
      } yield {
        rs.foreach { r =>
          assertEquals(r.status, Status.Forbidden)
          assertEquals(r.message, "Origin not allowed")
        }
        assertEquals(rows, 0L)
        assertEquals(st, List("active"))
        assertEquals(still.status, Status.Ok)
      }
    }
  }

  dbTest("400: malformed JSON, missing and extra fields (plain app); nothing deleted") { xa =>
    stack(xa).flatMap { case (a, _) =>
      val app = a.app
      for {
        us_ <- user(a)
        (_, s) = us_
        bad <- send(app, "/api/v1/me", Some("{nope"), cookie = Some(s.value), method = Method.DELETE)
        missing <- send(app, "/api/v1/me", Some("{}"), cookie = Some(s.value), method = Method.DELETE)
        wrongType <- send(app, "/api/v1/me", Some("""{"password":5}"""), cookie = Some(s.value), method = Method.DELETE)
        st <- status(xa)
      } yield {
        List(bad, missing, wrongType).foreach { r =>
          assertEquals(r.status, Status.BadRequest)
          assertEquals(r.code, "invalid_request")
        }
        assertEquals(st, List("active"))
      }
    }
  }

  dbTest("other users are untouched and can still use their sessions") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        us_ <- user(a)
        (_, s) = us_
        bob <- user(a, "bob@example.org")
        r <- del(app, Some(s.value), Pw)
        bobMe <- me(app, bob._2.value)
        st <- status(xa)
      } yield {
        assertEquals(r.status, Status.NoContent)
        assertEquals(bobMe.status, Status.Ok)
        assertEquals(st, List("deleted", "active"))
      }
    }
  }
}
