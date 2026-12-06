package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import java.util.UUID
import scala.concurrent.duration.*

private[api] final case class RateLimitSetup(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    ann: String,
    bob: String,
    firstThread: UUID,
    firstReply: UUID
)

/** 429 rate_limited on createThread and createComment, validated against openapi.yaml. */
class RateLimitHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin

  private def send(
      app: HttpApp[IO],
      method: Method,
      p: String,
      payload: Option[String],
      cookie: Option[String]
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(p))
    val withBody =
      payload.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = withBody.putHeaders(Header.Raw(ci"Origin", Origin))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def threadJson(text: String): String =
    Json
      .obj(
        "assembly" -> Json.fromString("GCF_000000001.1"),
        "sequence" -> Json.fromString("NC_000001.1"),
        "start" -> Json.fromLong(100),
        "end" -> Json.fromLong(200),
        "body" -> Json.fromString(text)
      )
      .noSpaces

  private def commentJson(text: String): String = Json.obj("body" -> Json.fromString(text)).noSpaces

  private def putThread(app: HttpApp[IO], id: UUID, cookie: String, text: String = "opening") =
    send(app, Method.PUT, s"/api/v1/threads/$id", Some(threadJson(text)), Some(cookie))

  private def putComment(app: HttpApp[IO], th: UUID, cid: UUID, cookie: String, text: String = "a reply") =
    send(app, Method.PUT, s"/api/v1/threads/$th/comments/$cid", Some(commentJson(text)), Some(cookie))

  private def user(a: TestApp.Accounts, address: String, name: String): IO[SecretToken] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(address).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount.from(token.value, address, name, Pw, acceptTerms = true).fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(_, s) => s
      case other                       => fail(s"$other")
    }

  private def commentCount(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM comment".query[Long].unique.transact(xa)

  private def threadCount(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM thread".query[Long].unique.transact(xa)

  /** Ann has made 20 comments (thread, 19 replies) one second apart; the clock is at the 20th second. */
  private def atLimit(xa: Transactor[IO]): IO[RateLimitSetup] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
      app = ContractValidator.validating(a.app)
      th = UUID.randomUUID()
      r0 <- putThread(app, th, ann.value)
      _ = assertEquals(r0.status, Status.Created)
      _ <- a.clock.update(_.plusSeconds(1))
      firstReply = UUID.randomUUID()
      _ <- (0 until 19).toList.traverse_ { i =>
        val id = if (i == 0) firstReply else UUID.randomUUID()
        putComment(app, th, id, ann.value, s"reply $i").map(r => assertEquals(r.status, Status.Created)) *>
          a.clock.update(_.plusSeconds(1))
      }
    } yield RateLimitSetup(a, app, ann.value, bob.value, th, firstReply)

  private def retryAfter(r: AccountsRes): Long =
    r.headers
      .get(ci"Retry-After")
      .map(_.head.value)
      .flatMap(_.toLongOption)
      .getOrElse(fail(s"no integer Retry-After in ${r.headers}"))

  dbTest("createThread at the limit: 429 rate_limited with Retry-After, nothing written") { xa =>
    atLimit(xa).flatMap { s =>
      for {
        before <- (threadCount(xa), commentCount(xa)).tupled
        r <- putThread(s.app, UUID.randomUUID(), s.ann)
        after <- (threadCount(xa), commentCount(xa)).tupled
      } yield {
        assertEquals(r.status, Status.TooManyRequests)
        assertEquals(r.code, "rate_limited")
        assertEquals(retryAfter(r), 3580L) // oldest at t0, now t0 + 20 s
        assert(retryAfter(r) >= 1)
        assertEquals(before, (1L, 20L))
        assertEquals(after, before)
      }
    }
  }

  dbTest("createComment at the limit: 429 rate_limited with Retry-After, nothing written") { xa =>
    atLimit(xa).flatMap { s =>
      for {
        r <- putComment(s.app, s.firstThread, UUID.randomUUID(), s.ann)
        n <- commentCount(xa)
        // the last second before the oldest leaves: header is still at least 1
        _ <- s.a.clock.set(t0.plusSeconds(3599).plusMillis(900))
        r2 <- putComment(s.app, s.firstThread, UUID.randomUUID(), s.ann)
      } yield {
        assertEquals(r.status, Status.TooManyRequests)
        assertEquals(r.code, "rate_limited")
        assertEquals(retryAfter(r), 3580L)
        assertEquals(n, 20L)
        assertEquals(r2.status, Status.TooManyRequests)
        assertEquals(retryAfter(r2), 1L)
      }
    }
  }

  dbTest("replays at the limit still return 200; other requests by the same user are 429; another user is fine") { xa =>
    atLimit(xa).flatMap { s =>
      for {
        replayReply <- putComment(s.app, s.firstThread, s.firstReply, s.ann, "reply 0")
        replayThread <- putThread(s.app, s.firstThread, s.ann)
        bobReply <- putComment(s.app, s.firstThread, UUID.randomUUID(), s.bob)
        blocked <- putComment(s.app, s.firstThread, UUID.randomUUID(), s.ann)
        // after the oldest leaves the window, Ann may post again
        _ <- s.a.clock.set(t0.plus(Duration.ofHours(1)))
        again <- putComment(s.app, s.firstThread, UUID.randomUUID(), s.ann)
      } yield {
        assertEquals(replayReply.status, Status.Ok)
        assertEquals(replayThread.status, Status.Ok)
        assertEquals(bobReply.status, Status.Created)
        assertEquals(blocked.status, Status.TooManyRequests)
        assertEquals(again.status, Status.Created)
      }
    }
  }

  dbTest("a conflicting request at the limit is 409, not 429") { xa =>
    atLimit(xa).flatMap { s =>
      for {
        r <- putComment(s.app, s.firstThread, s.firstReply, s.ann, "different text")
        t <- putThread(s.app, s.firstThread, s.ann, "different opening")
      } yield {
        assertEquals(r.status, Status.Conflict)
        assertEquals(t.status, Status.Conflict)
      }
    }
  }
}
