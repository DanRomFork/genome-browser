package genomebrowser.api

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.api.generated.definitions.ApiError
import genomebrowser.api.middleware.RequestIds
import genomebrowser.db.accounts.{InviteResult, SignUpResult}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite
import io.circe.Json
import io.circe.jawn.parse
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

class AccountsHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin

  private val SetCookie = ci"Set-Cookie"
  private val IssuedPattern =
    "^gb_session=([A-Za-z0-9_-]{43}); Max-Age=34560000; Path=/api; SameSite=Lax; Secure; HttpOnly$".r
  private val Cleared =
    "gb_session=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/api; SameSite=Lax; Secure; HttpOnly"

  private def send(
      app: HttpApp[IO],
      method: Method,
      path: String,
      body: Option[String] = None,
      origin: Option[String] = Some(Origin),
      cookie: Option[String] = None
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(path))
    val withBody = body.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = origin.fold(withBody)(o => withBody.putHeaders(Header.Raw(ci"Origin", o)))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def loginBody(email: String, password: String): String =
    Json.obj("email" -> Json.fromString(email), "password" -> Json.fromString(password)).noSpaces

  private def login(app: HttpApp[IO], email: String, password: String, origin: Option[String] = Some(Origin)) =
    send(app, Method.POST, "/api/v1/login", Some(loginBody(email, password)), origin)

  private def sessionOf(r: AccountsRes): String =
    r.cookie.collect { case IssuedPattern(t) => t }.getOrElse(fail(s"no session cookie in ${r.cookie}"))

  private def newUser(a: TestApp.Accounts, email: String = "ann@example.org", name: String = "Ann"): IO[SecretToken] =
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

  private def sessions(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)

  /** Contract-validated app plus the plain one, for deliberately off-contract requests. */
  private def stack(xa: Transactor[IO], auth: AuthConfig = TestApp.DefaultAuth) =
    TestApp.withAccounts(xa, t0, auth).map(a => (a, ContractValidator.validating(a.app)))

  // ---- login

  dbTest("login 200: exact cookie, Me body, content type") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        r <- login(app, "ann@example.org", Pw)
        me <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(sessionOf(r)))
      } yield {
        assertEquals(r.status, Status.Ok)
        assert(IssuedPattern.matches(r.cookie.getOrElse("")), r.cookie.toString)
        assertEquals(r.headers.get(SetCookie).map(_.size), Some(1))
        assertEquals(
          r.json,
          parse("""{"email":"ann@example.org","display_name":"Ann","created_at":"2026-12-06T10:00:00Z"}""").toOption.get
        )
        assert(r.response.contentType.exists(_.mediaType == MediaType.application.json))
        assert(r.response.headers.get(RequestIds.HeaderName).isDefined)
        assertEquals(me.status, Status.Ok)
        assertEquals(me.json, r.json)
      }
    }
  }

  dbTest("each login issues a different session") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        r1 <- login(app, "ann@example.org", Pw)
        r2 <- login(app, "ann@example.org", Pw)
      } yield assertNotEquals(sessionOf(r1), sessionOf(r2))
    }
  }

  dbTest("email is trimmed and lowercased; the Me body shows the normalised address") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        r <- login(app, "  ANN@Example.Org ", Pw)
      } yield {
        assertEquals(r.status, Status.Ok)
        assertEquals(r.json.hcursor.get[String]("email"), Right("ann@example.org"))
      }
    }
  }

  dbTest("COOKIE_SECURE=false drops Secure from the issued and the clearing cookie") { xa =>
    stack(xa, TestApp.DefaultAuth.copy(cookieSecure = false)).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        r <- login(app, "ann@example.org", Pw)
        out <- send(app, Method.POST, "/api/v1/logout")
      } yield {
        val c = r.cookie.getOrElse(fail("no cookie"))
        assert(
          c.matches("^gb_session=[A-Za-z0-9_-]{43}; Max-Age=34560000; Path=/api; SameSite=Lax; HttpOnly$"),
          c
        )
        assertEquals(
          out.cookie,
          Some("gb_session=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/api; SameSite=Lax; HttpOnly")
        )
      }
    }
  }

  dbTest("wrong password, unknown email, empty email and deleted user give byte-identical 401s") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        _ <- newUser(a, "gone@example.org", "Gone")
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = $t0 WHERE email = 'gone@example.org'""".update.run.transact(xa)
        rs <- List(
          ("ann@example.org", "wrong password here"),
          ("nobody@example.org", "wrong password here"),
          ("", Pw),
          ("   ", Pw),
          ("gone@example.org", Pw),
          ("ann@example.org", "")
        ).traverse { case (e, p) => login(app, e, p) }
        n <- sessions(xa)
      } yield {
        val expected = """{"error":{"code":"unauthenticated","message":"Email or password is incorrect"}}"""
        rs.foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(parse(r.text), parse(expected))
          assertEquals(r.cookie, None)
          assertEquals(r.response.contentType, rs.head.response.contentType)
        }
        assertEquals(rs.map(_.text).distinct.size, 1, "bodies must be byte-identical")
        assertEquals(n, 2L, "one sign-up session per user, none from failed logins")
      }
    }
  }

  dbTest("oversize inputs are a 401 (never 500) and not a session") { xa =>
    // These break the documented maxLength, so they bypass the contract validator on purpose.
    TestApp.withAccounts(xa, t0).flatMap { a =>
      for {
        _ <- newUser(a)
        long <- login(a.app, "x" * 400 + "@example.org", Pw)
        longPw <- login(a.app, "ann@example.org", "p" * 5000)
        edge <- login(a.app, "x" * 310 + "@example.org", Pw) // exactly 322 chars, just over the schema cap
        n <- sessions(xa)
      } yield {
        // Guardrail enforces no maxLength, so these reach the service: invalid credentials, never a 500.
        List(long, longPw, edge).foreach { r =>
          assertEquals(r.status, Status.Unauthorized, r.text)
          assertEquals(r.code, "unauthenticated")
        }
        assertEquals(n, 1L)
      }
    }
  }

  private def assertInvalidRequest(a: TestApp.Accounts, inputs: List[String]): IO[Unit] =
    inputs
      .traverse(b => send(a.app, Method.POST, "/api/v1/login", Some(b)).tupleLeft(b))
      .map(_.foreach { case (in, r) =>
        assertEquals(r.status, Status.BadRequest, s"input: '$in'; body: ${r.text}; headers: ${r.headers}")
        assertEquals(r.code, "invalid_request")
        assert(r.json.as[ApiError].isRight)
        assert(r.response.contentType.exists(_.mediaType == MediaType.application.json), s"input '$in'")
      })

  dbTest("syntactically malformed JSON is a 400 invalid_request ApiError") { xa =>
    TestApp.withAccounts(xa, t0).flatMap(assertInvalidRequest(_, List("{not json", "", "{\"email\":")))
  }

  // Valid JSON of the wrong shape: guardrail answers 422 (no Content-Type); ErrorMapping rewrites it to 400.
  dbTest("valid JSON of the wrong shape is a 400 invalid_request ApiError") { xa =>
    TestApp
      .withAccounts(xa, t0)
      .flatMap(
        assertInvalidRequest(_, List("[]", "{}", """{"email":"a@b.c"}""", """{"email":1,"password":2}""", "null"))
      )
  }

  // ---- login rate limit

  private val RetryAfter = ci"Retry-After"
  private val Unauthenticated401 =
    """{"error":{"code":"unauthenticated","message":"Email or password is incorrect"}}"""
  private val RateLimited429 =
    """{"error":{"code":"rate_limited","message":"Too many failed sign-in attempts; try again later"}}"""

  dbTest("sixth login attempt is 429: ApiError body, integer Retry-After, no cookie; 401 bodies stay unchanged") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        fails <- List.fill(5)(()).traverse(_ => login(app, "ann@example.org", "wrong password here"))
        blocked <- login(app, "ann@example.org", "wrong password here")
        blockedGood <- login(app, "ann@example.org", Pw)
        n <- sessions(xa)
      } yield {
        fails.foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(parse(r.text), parse(Unauthenticated401))
          assertEquals(r.headers.get(RetryAfter), None)
        }
        List(blocked, blockedGood).foreach { r =>
          assertEquals(r.status, Status.TooManyRequests)
          assertEquals(parse(r.text), parse(RateLimited429))
          assertEquals(r.code, "rate_limited")
          assert(r.json.as[ApiError].isRight)
          assertEquals(r.headers.get(RetryAfter).map(_.head.value), Some("900"))
          assertEquals(r.cookie, None)
          assert(r.response.contentType.exists(_.mediaType == MediaType.application.json))
          assert(r.response.headers.get(RequestIds.HeaderName).isDefined)
        }
        assertEquals(n, 1L, "only the sign-up session; the blocked correct password got none")
      }
    }
  }

  dbTest("Retry-After counts down with the clock and the key is released after the window") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        _ <- List.fill(5)(()).traverse(_ => login(app, "ann@example.org", "wrong password here"))
        _ <- a.clock.update(_.plusSeconds(100).plusMillis(500))
        mid <- login(app, "ann@example.org", Pw)
        _ <- a.clock.set(t0.plus(Duration.ofMinutes(15)))
        freed <- login(app, "ann@example.org", Pw)
      } yield {
        assertEquals(mid.status, Status.TooManyRequests)
        assertEquals(mid.headers.get(RetryAfter).map(_.head.value), Some("800")) // 799.5 s rounded up
        assertEquals(freed.status, Status.Ok)
      }
    }
  }

  dbTest("known and unknown emails get identical 429s (status, body, Retry-After)") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        known <- List.fill(5)(()).traverse(_ => login(app, "ann@example.org", "wrong password here")) *>
          login(app, "ann@example.org", "wrong password here")
        unknown <- List.fill(5)(()).traverse(_ => login(app, "nobody@example.org", "wrong password here")) *>
          login(app, "nobody@example.org", "wrong password here")
        padded <- login(app, "  NOBODY@example.org ", Pw)
      } yield List(unknown, padded).foreach { r =>
        assertEquals(r.status, known.status)
        assertEquals(r.text, known.text)
        assertEquals(r.headers.get(RetryAfter).map(_.head.value), known.headers.get(RetryAfter).map(_.head.value))
        assertEquals(r.status, Status.TooManyRequests)
      }
    }
  }

  dbTest("a throttled email does not affect other emails, and a bad Origin never touches the throttle") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        _ <- newUser(a, "bob@example.org", "Bob")
        _ <- List.fill(7)(()).traverse(_ => login(app, "ann@example.org", "wrong password here", origin = None))
        rowsAfterBadOrigin <- sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
        _ <- List.fill(5)(()).traverse(_ => login(app, "ann@example.org", "wrong password here"))
        bob <- login(app, "bob@example.org", Pw)
        ann <- login(app, "ann@example.org", Pw)
      } yield {
        assertEquals(rowsAfterBadOrigin, 0L)
        assertEquals(bob.status, Status.Ok)
        assertEquals(ann.status, Status.TooManyRequests)
      }
    }
  }

  dbTest("a successful login resets the HTTP-visible counter") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        _ <- List.fill(4)(()).traverse(_ => login(app, "ann@example.org", "wrong password here"))
        ok <- login(app, "ann@example.org", Pw)
        more <- List.fill(4)(()).traverse(_ => login(app, "ann@example.org", "wrong password here"))
        ok2 <- login(app, "ann@example.org", Pw)
      } yield {
        assertEquals(ok.status, Status.Ok)
        assertEquals(more.map(_.status).distinct, List(Status.Unauthorized))
        assertEquals(ok2.status, Status.Ok)
      }
    }
  }

  dbTest("emails with NUL, control or non-ASCII characters are the normal 401, never a 500, and write no rows") { xa =>
    // Outside the documented pattern on purpose, so these go to the plain app.
    def ch(code: Int): String = Character.toString(code)
    val emails = List(
      "a" + ch(0) + "b@example.org",
      ch(0),
      "a" + ch(1) + "b@example.org",
      "jos" + ch(0xe9) + "@example.org",
      ch(0x4f60) + "@x.org"
    )
    TestApp.withAccounts(xa, t0).flatMap { a =>
      for {
        _ <- newUser(a)
        rs <- emails.flatMap(List.fill(7)(_)).traverse(e => login(a.app, e, Pw))
        n <- sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
      } yield {
        rs.foreach { r =>
          assertEquals(r.status, Status.Unauthorized, r.text)
          assertEquals(parse(r.text), parse(Unauthenticated401))
        }
        assertEquals(n, 0L)
      }
    }
  }

  // ---- /me

  dbTest("GET /me: 401 without a cookie, with a malformed or unknown cookie, and after expiry") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a)
        none <- send(app, Method.GET, "/api/v1/me", origin = None)
        garbage <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some("garbage"))
        unknown <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some("A" * 43))
        ok <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(s.value))
        _ <- a.clock.update(_.plus(Duration.ofDays(30)))
        expired <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(s.value))
      } yield {
        assertEquals(ok.status, Status.Ok)
        List(none, garbage, unknown, expired).foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
          assertEquals(r.cookie, None)
        }
      }
    }
  }

  dbTest("GET /me uses the first well-formed gb_session cookie") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a)
        req = Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/me"))
          .putHeaders(Header.Raw(ci"Cookie", s"gb_session=bad; other=1; gb_session=${s.value}"))
        r <- app.run(req)
      } yield assertEquals(r.status, Status.Ok)
    }
  }

  // ---- logout

  dbTest("logout: 204, exact clearing cookie, session dead afterwards, other session alive") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s1 <- newUser(a)
        l2 <- login(app, "ann@example.org", Pw)
        s2 = sessionOf(l2)
        out <- send(app, Method.POST, "/api/v1/logout", cookie = Some(s1.value))
        old <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(s1.value))
        other <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(s2))
        n <- sessions(xa)
      } yield {
        assertEquals(out.status, Status.NoContent)
        assertEquals(out.cookie, Some(Cleared))
        assertEquals(out.text, "")
        assertEquals(old.status, Status.Unauthorized)
        assertEquals(other.status, Status.Ok)
        assertEquals(n, 1L)
      }
    }
  }

  dbTest("logout without a cookie, or with a garbage or expired one, is an idempotent 204 with the clearing cookie") {
    xa =>
      stack(xa).flatMap { case (a, app) =>
        for {
          s <- newUser(a)
          none <- send(app, Method.POST, "/api/v1/logout")
          garbage <- send(app, Method.POST, "/api/v1/logout", cookie = Some("garbage"))
          first <- send(app, Method.POST, "/api/v1/logout", cookie = Some(s.value))
          again <- send(app, Method.POST, "/api/v1/logout", cookie = Some(s.value))
        } yield List(none, garbage, first, again).foreach { r =>
          assertEquals(r.status, Status.NoContent)
          assertEquals(r.cookie, Some(Cleared))
        }
      }
  }

  // ---- Origin

  dbTest("POST /login: missing, null, foreign, http and decorated Origins are 403 and touch nothing") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        before <- sessions(xa)
        rs <- List(
          None,
          Some("null"),
          Some("https://evil.example"),
          Some("http://localhost"),
          Some("https://localhost/"),
          Some("https://localhost:8443"),
          Some("HTTPS://LOCALHOST"),
          Some("")
        ).traverse(o => login(app, "ann@example.org", Pw, o).tupleLeft(o))
        after <- sessions(xa)
        ok <- login(app, "ann@example.org", Pw, Some(Origin))
      } yield {
        rs.foreach { case (o, r) =>
          assertEquals(r.status, Status.Forbidden, s"origin $o")
          assertEquals(r.code, "forbidden")
          assertEquals(r.message, "Origin not allowed")
          assertEquals(r.cookie, None)
          assert(r.response.headers.get(RequestIds.HeaderName).isDefined, s"request id for origin $o")
        }
        assertEquals(after, before)
        assertEquals(ok.status, Status.Ok)
      }
    }
  }

  dbTest("every configured origin is accepted; others are not") { xa =>
    val auth = AuthConfig(cookieSecure = true, Set("https://a.example", "http://localhost:5173"))
    stack(xa, auth).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        a1 <- login(app, "ann@example.org", Pw, Some("https://a.example"))
        a2 <- login(app, "ann@example.org", Pw, Some("http://localhost:5173"))
        no <- login(app, "ann@example.org", Pw, Some("https://localhost"))
      } yield assertEquals((a1.status, a2.status, no.status), (Status.Ok, Status.Ok, Status.Forbidden))
    }
  }

  dbTest("two Origin headers are rejected even when one is allowed") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- newUser(a)
        req = Request[IO](Method.POST, Uri.unsafeFromString("/api/v1/login"))
          .withEntity(loginBody("ann@example.org", Pw))
          .withContentType(`Content-Type`(MediaType.application.json))
          .putHeaders(Header.Raw(ci"Origin", Origin), Header.Raw(ci"Origin", "https://evil.example"))
        r <- app.run(req)
      } yield assertEquals(r.status, Status.Forbidden)
    }
  }

  dbTest("logout with a bad Origin is 403 and does not end the session") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        s <- newUser(a)
        bad <- send(app, Method.POST, "/api/v1/logout", origin = Some("https://evil.example"), cookie = Some(s.value))
        missing <- send(app, Method.POST, "/api/v1/logout", origin = None, cookie = Some(s.value))
        me <- send(app, Method.GET, "/api/v1/me", origin = None, cookie = Some(s.value))
      } yield {
        assertEquals((bad.status, missing.status), (Status.Forbidden, Status.Forbidden))
        assertEquals(me.status, Status.Ok)
      }
    }
  }

  dbTest("POST, PATCH, PUT and DELETE to any path without Origin are 403 before routing; GET and HEAD pass") { xa =>
    TestApp.withAccounts(xa, t0).flatMap { a =>
      for {
        writes <- List(Method.POST, Method.PATCH, Method.PUT, Method.DELETE).traverse(m =>
          List(
            send(a.app, m, "/api/v1/nope", origin = None),
            send(a.app, m, "/api/v1/me", origin = None),
            send(a.app, m, "/api/v1/me", origin = Some("null"))
          ).sequence
        )
        health <- send(a.app, Method.GET, "/api/v1/health", origin = None)
        head <- send(a.app, Method.HEAD, "/api/v1/health", origin = None)
        unknownGet <- send(a.app, Method.GET, "/api/v1/nope", origin = None)
        allowedUnknown <- send(a.app, Method.POST, "/api/v1/nope", origin = Some(Origin))
      } yield {
        writes.flatten.foreach { r =>
          assertEquals(r.status, Status.Forbidden)
          assertEquals(r.message, "Origin not allowed")
        }
        assertEquals(health.status, Status.Ok)
        assertNotEquals(head.status, Status.Forbidden)
        assertEquals(unknownGet.status, Status.NotFound)
        assertNotEquals(allowedUnknown.status, Status.Forbidden)
      }
    }
  }

  // ---- timing sanity (hasher calls, not wall-clock)

  dbTest("an unknown email still costs one hash verification over HTTP") { xa =>
    for {
      calls <- Ref.of[IO, Int](0)
      a <- TestApp.withAccounts(
        xa,
        t0,
        decorate = inner =>
          new PasswordHasher[IO] {
            def hash(p: NewPassword) = inner.hash(p)
            def verify(p: Password, h: PasswordHash) = calls.update(_ + 1) *> inner.verify(p, h)
            def needsRehash(h: PasswordHash) = inner.needsRehash(h)
          }
      )
      app = ContractValidator.validating(a.app)
      _ <- newUser(a)
      _ <- calls.set(0)
      _ <- login(app, "nobody@example.org", "wrong password here")
      unknown <- calls.getAndSet(0)
      _ <- login(app, "ann@example.org", "wrong password here")
      wrong <- calls.getAndSet(0)
    } yield assertEquals((unknown, wrong), (1, 1))
  }
}

private[api] final case class AccountsRes(status: Status, headers: Headers, text: String, response: Response[IO]) {
  def json: Json = parse(text).fold(e => throw e, j => j)
  def cookie: Option[String] = headers.get(ci"Set-Cookie").map(_.head.value)
  def code: String = json.hcursor.downField("error").get[String]("code").fold(e => throw e, x => x)
  def message: String = json.hcursor.downField("error").get[String]("message").fold(e => throw e, x => x)
}
