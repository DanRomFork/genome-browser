package genomebrowser.api

import cats.effect.IO
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** B5.3: the stored preview is the Markdown-stripped text; bodies are returned exactly as typed. */
class MarkdownPreviewHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Asm = "GCF_000000001.1"
  private val markers = s"/api/v1/assemblies/$Asm/markers?seq=NC_000001.1&start=0&end=5000"
  private val list = s"/api/v1/assemblies/$Asm/threads"

  private val md = "Is **exon 3** of *LOC123* real? See [paper](https://doi.org/10.1/x)."
  private val stripped = "Is exon 3 of LOC123 real? See paper."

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
    val withOrigin = if (method == Method.GET) withBody else withBody.putHeaders(Header.Raw(ci"Origin", Origin))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def threadBody(text: String) =
    Json
      .obj(
        "assembly" -> Json.fromString(Asm),
        "sequence" -> Json.fromString("NC_000001.1"),
        "start" -> Json.fromLong(100),
        "end" -> Json.fromLong(200),
        "body" -> Json.fromString(text)
      )
      .noSpaces

  private def putThread(app: HttpApp[IO], th: UUID, text: String, cookie: String) =
    send(app, Method.PUT, s"/api/v1/threads/$th", Some(threadBody(text)), Some(cookie))

  private def edit(app: HttpApp[IO], cid: UUID, text: String, rev: Long, cookie: String) =
    send(
      app,
      Method.PATCH,
      s"/api/v1/comments/$cid",
      Some(
        Json.obj("body" -> Json.fromString(text), "expected_revision" -> Json.fromLong(rev)).noSpaces
      ),
      Some(cookie)
    )

  private def previewOf(r: AccountsRes): String =
    r.json.hcursor.downField("threads").downArray.get[String]("preview").fold(e => fail(e.toString), identity)

  private def firstBody(r: AccountsRes): String =
    r.json.hcursor
      .downField("comments")
      .downArray
      .get[String]("body")
      .fold(e => fail(e.toString), identity)

  private def stored(xa: Transactor[IO], th: UUID): IO[String] =
    sql"SELECT preview FROM thread WHERE id = $th".query[String].unique.transact(xa)

  private def stack(xa: Transactor[IO]): IO[(TestApp.Accounts, HttpApp[IO], String)] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      inv <- a.admin.createInvite(EmailAddress.from("ann@example.org").fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount
        .from(token.value, "ann@example.org", "Ann", Pw, acceptTerms = true)
        .fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
      cookie = res match {
        case SignUpResult.SignedUp(_, s) => s.value
        case other                       => fail(s"$other")
      }
    } yield (a, ContractValidator.validating(a.app), cookie)

  dbTest("a Markdown opener: stored preview, markers and thread list show stripped text; GET keeps the raw body") {
    xa =>
      stack(xa).flatMap { case (_, app, ann) =>
        val th = UUID.randomUUID()
        for {
          c <- putThread(app, th, md, ann)
          m <- send(app, Method.GET, markers, None, None)
          l <- send(app, Method.GET, list, None, None)
          g <- send(app, Method.GET, s"/api/v1/threads/$th", None, None)
          db <- stored(xa, th)
        } yield {
          assertEquals(c.status, Status.Created, c.text)
          assertEquals(firstBody(c), md)
          assertEquals(db, stripped)
          assertEquals(previewOf(m), stripped)
          assertEquals(previewOf(l), stripped)
          assertEquals(firstBody(g), md)
        }
      }
  }

  dbTest("editing the opener to Markdown updates the stored preview; the body stays raw") { xa =>
    stack(xa).flatMap { case (a, app, ann) =>
      val th = UUID.randomUUID()
      for {
        c <- putThread(app, th, "plain text", ann)
        cid = c.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
        _ <- a.clock.update(_.plusSeconds(10))
        e <- edit(app, cid, md, 1, ann)
        m <- send(app, Method.GET, markers, None, None)
        l <- send(app, Method.GET, list, None, None)
        g <- send(app, Method.GET, s"/api/v1/threads/$th", None, None)
        db <- stored(xa, th)
      } yield {
        assertEquals(e.status, Status.Ok, e.text)
        assertEquals(db, stripped)
        assertEquals(previewOf(m), stripped)
        assertEquals(previewOf(l), stripped)
        assertEquals(firstBody(g), md)
      }
    }
  }

  dbTest("an opener that strips to nothing keeps its raw text as the preview") { xa =>
    stack(xa).flatMap { case (_, app, ann) =>
      val th = UUID.randomUUID()
      for {
        c <- putThread(app, th, "---", ann)
        l <- send(app, Method.GET, list, None, None)
        db <- stored(xa, th)
      } yield {
        assertEquals(c.status, Status.Created, c.text)
        assertEquals(db, "---")
        assertEquals(previewOf(l), "---")
      }
    }
  }

  dbTest("a long Markdown opener is cut after stripping") { xa =>
    stack(xa).flatMap { case (_, app, ann) =>
      val th = UUID.randomUUID()
      val raw = "**" + "a" * 200 + "** [link](https://example.org/" + "u" * 100 + ")"
      for {
        c <- putThread(app, th, raw, ann)
        db <- stored(xa, th)
        g <- send(app, Method.GET, s"/api/v1/threads/$th", None, None)
      } yield {
        assertEquals(c.status, Status.Created, c.text)
        assertEquals(db, "a" * 139 + "…")
        assertEquals(firstBody(g), raw)
      }
    }
  }
}
