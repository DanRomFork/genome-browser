package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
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

private[api] final case class RevStack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    ann: String,
    bob: String,
    th: UUID,
    opening: UUID
)

/** GET /comments/{cid}/revisions, every documented exchange validated against openapi.yaml. */
class CommentRevisionsHttpSuite extends DatabaseSuite {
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
    val withOrigin = if (method == Method.GET) withBody else withBody.putHeaders(Header.Raw(ci"Origin", Origin))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def revs(app: HttpApp[IO], cid: String, cookie: Option[String]) =
    send(app, Method.GET, s"/api/v1/comments/$cid/revisions", None, cookie)

  private def user(a: TestApp.Accounts, address: String, name: String): IO[(User, SecretToken)] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(address).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount.from(token.value, address, name, Pw, acceptTerms = true).fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(u, s) => (u, s)
      case other                       => fail(s"$other")
    }

  private def stack(xa: Transactor[IO]): IO[RevStack] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
      app = ContractValidator.validating(a.app)
      th = UUID.randomUUID()
      payload = Json
        .obj(
          "assembly" -> Json.fromString("GCF_000000001.1"),
          "sequence" -> Json.fromString("NC_000001.1"),
          "start" -> Json.fromLong(100),
          "end" -> Json.fromLong(200),
          "body" -> Json.fromString("opening")
        )
        .noSpaces
      r <- send(app, Method.PUT, s"/api/v1/threads/$th", Some(payload), Some(ann._2.value))
      _ = assertEquals(r.status, Status.Created, r.text)
      opening = r.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
    } yield RevStack(a, app, a.app, ann._2.value, bob._2.value, th, opening)

  private def patch(s: RevStack, cid: UUID, text: String, rev: Long, cookie: String) =
    send(
      s.app,
      Method.PATCH,
      s"/api/v1/comments/$cid",
      Some(Json.obj("body" -> Json.fromString(text), "expected_revision" -> Json.fromLong(rev)).noSpaces),
      Some(cookie)
    )

  private def items(r: AccountsRes): Vector[Json] =
    r.json.hcursor.downField("revisions").focus.flatMap(_.asArray).getOrElse(fail(r.text))

  dbTest("200 anonymous: exact shape, one item for an unedited comment, no null") { xa =>
    stack(xa).flatMap { s =>
      revs(s.app, s.opening.toString, None).map { r =>
        assertEquals(r.status, Status.Ok, r.text)
        assert(!r.text.contains("null"), r.text)
        assertEquals(r.json.asObject.map(_.keys.toList), Some(List("revisions")))
        val l = items(r)
        assertEquals(l.size, 1)
        assertEquals(l.head.asObject.map(_.keys.toSet), Some(Set("revision", "body", "created_at")))
        assertEquals(l.head.hcursor.get[Int]("revision"), Right(1))
        assertEquals(l.head.hcursor.get[String]("body"), Right("opening"))
        assertEquals(l.head.hcursor.get[Instant]("created_at"), Right(t0))
      }
    }
  }

  dbTest("anonymous, author, other user, garbage cookie: identical bodies") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- s.a.clock.update(_.plusSeconds(60))
        _ <- patch(s, s.opening, "opening v2", 1, s.ann)
        an <- revs(s.app, s.opening.toString, None)
        au <- revs(s.app, s.opening.toString, Some(s.ann))
        bo <- revs(s.app, s.opening.toString, Some(s.bob))
        ga <- revs(s.app, s.opening.toString, Some("garbage"))
      } yield List(an, au, bo, ga).foreach { r =>
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(r.text, an.text)
      }
    }
  }

  dbTest("PATCH then GET: new version last, times and bodies match") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- s.a.clock.update(_.plusSeconds(60))
        p1 <- patch(s, s.opening, "second", 1, s.ann)
        _ <- s.a.clock.update(_.plusSeconds(60))
        p2 <- patch(s, s.opening, "third", 2, s.ann)
        r <- revs(s.app, s.opening.toString, None)
      } yield {
        assertEquals(p1.status, Status.Ok, p1.text)
        assertEquals(p2.status, Status.Ok, p2.text)
        val l = items(r)
        assertEquals(l.map(_.hcursor.get[Int]("revision").toOption.get), Vector(1, 2, 3))
        assertEquals(l.map(_.hcursor.get[String]("body").toOption.get), Vector("opening", "second", "third"))
        assertEquals(
          l.map(_.hcursor.get[Instant]("created_at").toOption.get),
          Vector(t0, t0.plusSeconds(60), t0.plusSeconds(120))
        )
        assertEquals(
          p2.json.hcursor.get[Instant]("edited_at").toOption,
          l.last.hcursor.get[Instant]("created_at").toOption
        )
      }
    }
  }

  dbTest("404 not_found for an unknown id; a malformed id is the unknown-route 404 (plain app)") { xa =>
    stack(xa).flatMap { s =>
      for {
        r <- revs(s.app, UUID.randomUUID().toString, None)
        bad <- revs(s.plain, "not-a-uuid", None)
      } yield {
        assertEquals(r.status, Status.NotFound, r.text)
        assertEquals(r.code, "not_found")
        assertEquals(bad.status, Status.NotFound)
      }
    }
  }

  dbTest("410 for deleted and hidden comments, also for the author's own session; no body text leaks") { xa =>
    stack(xa).flatMap { s =>
      val del = UUID.randomUUID()
      val hid = UUID.randomUUID()
      def reply(cid: UUID, text: String) =
        send(
          s.app,
          Method.PUT,
          s"/api/v1/threads/${s.th}/comments/$cid",
          Some(Json.obj("body" -> Json.fromString(text)).noSpaces),
          Some(s.bob)
        )
      for {
        _ <- reply(del, "secret-deleted")
        _ <- reply(hid, "secret-hidden")
        _ <- patch(s, del, "secret-deleted-v2", 1, s.bob)
        _ <- send(s.app, Method.DELETE, s"/api/v1/comments/$del", None, Some(s.bob))
        _ <- sql"UPDATE comment SET status = 'hidden', hidden_at = $t0 WHERE id = $hid".update.run.transact(xa)
        rs <- List(None, Some(s.bob), Some(s.ann)).flatMap(c => List(del, hid).map(i => (i, c))).traverse {
          case (i, c) =>
            revs(s.app, i.toString, c)
        }
      } yield rs.foreach { r =>
        assertEquals(r.status, Status.Gone, r.text)
        assertEquals(r.code, "gone")
        assert(!r.text.contains("secret"), r.text)
      }
    }
  }

  dbTest("410 for the opening comment once the whole thread is removed") { xa =>
    stack(xa).flatMap { s =>
      for {
        d <- send(s.app, Method.DELETE, s"/api/v1/comments/${s.opening}", None, Some(s.ann))
        r <- revs(s.app, s.opening.toString, Some(s.ann))
      } yield {
        assertEquals(d.status.isSuccess, true, d.text)
        assertEquals(r.status, Status.Gone, r.text)
      }
    }
  }
}
