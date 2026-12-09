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

private[api] final case class CommentsStack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    ann: (User, SecretToken),
    bob: (User, SecretToken)
)

/** PUT /threads/{id}/comments/{cid} and DELETE /comments/{cid}, validated against openapi.yaml. */
class CommentsHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Removed = "This thread has been removed"

  private def newId() = UUID.randomUUID()

  private def send(
      app: HttpApp[IO],
      method: Method,
      p: String,
      payload: Option[String],
      origin: Option[String],
      cookie: Option[String]
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(p))
    val withBody =
      payload.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = origin.fold(withBody)(o => withBody.putHeaders(Header.Raw(ci"Origin", o)))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def threadBody(text: String = "opening") =
    Json.obj(
      "assembly" -> Json.fromString("GCF_000000001.1"),
      "sequence" -> Json.fromString("NC_000001.1"),
      "start" -> Json.fromLong(100),
      "end" -> Json.fromLong(200),
      "body" -> Json.fromString(text)
    )

  private def commentBody(text: String) = Json.obj("body" -> Json.fromString(text))

  private def reply(
      app: HttpApp[IO],
      th: UUID,
      cid: UUID,
      text: String,
      cookie: Option[String],
      origin: Option[String] = Some(Origin)
  ) =
    send(app, Method.PUT, s"/api/v1/threads/$th/comments/$cid", Some(commentBody(text).noSpaces), origin, cookie)

  private def del(app: HttpApp[IO], cid: UUID, cookie: Option[String], origin: Option[String] = Some(Origin)) =
    send(app, Method.DELETE, s"/api/v1/comments/$cid", None, origin, cookie)

  private def getThread(app: HttpApp[IO], th: UUID) = send(app, Method.GET, s"/api/v1/threads/$th", None, None, None)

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

  /** Stack with a thread already opened by Ann. */
  private def stack(xa: Transactor[IO]): IO[(CommentsStack, UUID, UUID)] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
      s = CommentsStack(a, ContractValidator.validating(a.app), a.app, ann, bob)
      th = newId()
      r <- send(
        s.app,
        Method.PUT,
        s"/api/v1/threads/$th",
        Some(threadBody().noSpaces),
        Some(Origin),
        Some(ann._2.value)
      )
      opening = r.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
    } yield (s, th, opening)

  private def rows(xa: Transactor[IO]): IO[(Long, String)] =
    (
      sql"SELECT count(*) FROM comment".query[Long].unique,
      sql"SELECT string_agg(status, ',' ORDER BY seq) FROM comment".query[String].unique
    ).tupled.transact(xa)

  private def noNulls(r: AccountsRes): Unit = assert(!r.text.contains("null"), s"null in ${r.text}")

  // PUT ---------------------------------------------------------------------------------------------------------

  dbTest("PUT reply: 201 with the Comment, same request 200 with identical body, one new row") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      for {
        r1 <- reply(s.app, th, cid, "a reply", Some(s.bob._2.value))
        r2 <- reply(s.app, th, cid, "a reply", Some(s.bob._2.value))
        n <- rows(xa)
        g <- getThread(s.app, th)
      } yield {
        assertEquals(r1.status, Status.Created, r1.text)
        assertEquals(r2.status, Status.Ok, r2.text)
        assertEquals(r2.text, r1.text)
        val c = r1.json.hcursor
        assertEquals(c.get[UUID]("id"), Right(cid))
        assertEquals(c.get[String]("status"), Right("visible"))
        assertEquals(c.get[String]("body"), Right("a reply"))
        assertEquals(c.get[Boolean]("mine"), Right(true))
        assertEquals(c.downField("author").get[String]("display_name"), Right("Bob"))
        assertEquals(c.downField("author").get[Boolean]("deleted"), Right(false))
        assertEquals(n, (2L, "visible,visible"))
        assertEquals(g.json.hcursor.get[Int]("comment_count"), Right(2))
        noNulls(r1)
        noNulls(r2)
      }
    }
  }

  dbTest("PUT reply: 409 for a different body, author or thread; nothing written") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      val other = newId()
      for {
        _ <- send(
          s.app,
          Method.PUT,
          s"/api/v1/threads/$other",
          Some(threadBody("o").noSpaces),
          Some(Origin),
          Some(s.ann._2.value)
        )
        _ <- reply(s.app, th, cid, "a reply", Some(s.bob._2.value))
        n0 <- rows(xa)
        a <- reply(s.app, th, cid, "changed", Some(s.bob._2.value))
        b <- reply(s.app, th, cid, "a reply", Some(s.ann._2.value))
        c <- reply(s.app, other, cid, "a reply", Some(s.bob._2.value))
        n1 <- rows(xa)
      } yield {
        List(a, b, c).foreach { r =>
          assertEquals(r.status, Status.Conflict, r.text)
          assertEquals(r.code, "conflict")
          assertEquals(r.message, "A comment with this id already exists with different content")
        }
        assertEquals(n0, n1)
      }
    }
  }

  dbTest("PUT reply: 404 for an unknown thread; 410 for a deleted thread; 410 for a replay of a removed comment") {
    xa =>
      stack(xa).flatMap { case (s, th, opening) =>
        val gone = newId()
        val cid = newId()
        for {
          nf <- reply(s.app, newId(), newId(), "x", Some(s.bob._2.value))
          _ <- reply(s.app, th, cid, "second", Some(s.bob._2.value))
          _ <- del(s.app, cid, Some(s.bob._2.value))
          cg <- reply(s.app, th, cid, "second", Some(s.bob._2.value))
          _ <- send(
            s.app,
            Method.PUT,
            s"/api/v1/threads/$gone",
            Some(threadBody("g").noSpaces),
            Some(Origin),
            Some(s.ann._2.value)
          )
          goneOpening <- sql"SELECT id FROM comment WHERE thread_id = $gone".query[UUID].unique.transact(xa)
          _ <- del(s.app, goneOpening, Some(s.ann._2.value))
          tg <- reply(s.app, gone, newId(), "x", Some(s.bob._2.value))
          n0 <- rows(xa)
          _ <- del(s.app, opening, Some(s.ann._2.value))
          n1 <- rows(xa)
        } yield {
          assertEquals(nf.status, Status.NotFound, nf.text)
          assertEquals(nf.code, "not_found")
          assertEquals(nf.message, "No thread with that id")
          assertEquals(cg.status, Status.Gone, cg.text)
          assertEquals(cg.code, "gone")
          assertEquals(cg.message, "This comment has been removed")
          assertEquals(tg.status, Status.Gone, tg.text)
          assertEquals(tg.message, Removed)
          assertEquals(n0._1, 3L)
          assertEquals(n1._1, 3L) // deletes never remove rows
        }
      }
  }

  dbTest("PUT reply: 401 without or with a garbage cookie; 403 without or with a foreign Origin; nothing written") {
    xa =>
      stack(xa).flatMap { case (s, th, _) =>
        for {
          a <- reply(s.app, th, newId(), "x", None)
          b <- reply(s.app, th, newId(), "x", Some("garbage"))
          c <- reply(s.app, th, newId(), "x", Some(s.bob._2.value), origin = None)
          d <- reply(s.app, th, newId(), "x", Some(s.bob._2.value), origin = Some("https://evil.example"))
          n <- rows(xa)
        } yield {
          List(a, b).foreach { r =>
            assertEquals(r.status, Status.Unauthorized, r.text)
            assertEquals(r.code, "unauthenticated")
            assertEquals(r.message, "Not signed in")
          }
          assertEquals(c.status, Status.Forbidden, c.text)
          assertEquals(d.status, Status.Forbidden, d.text)
          assertEquals(n._1, 1L)
        }
      }
  }

  private val invalid: List[(String, String, String)] = List(
    ("blank body", "  \n\t ", "body must contain at least one non-whitespace character"),
    ("too long body", "x" * 10001, "body must have at most 10000 characters"),
    (
      "control character",
      "a\u0001b",
      "body must not contain control characters other than tab and line breaks, or unpaired surrogates"
    )
  )

  invalid.foreach { case (name, text, expected) =>
    dbTest(s"PUT reply: 400 for $name; nothing written") { xa =>
      stack(xa).flatMap { case (s, th, _) =>
        for {
          r <- reply(s.app, th, newId(), text, Some(s.bob._2.value))
          n <- rows(xa)
        } yield {
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assert(r.message.contains(expected), r.message)
          assertEquals(n._1, 1L)
        }
      }
    }
  }

  dbTest(
    "PUT reply: malformed JSON, missing body, wrong type are 400; malformed UUIDs are the unknown-route 404 (plain app)"
  ) { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      def raw(p: String, b: String) = send(s.plain, Method.PUT, p, Some(b), Some(Origin), Some(s.bob._2.value))
      val ok = s"/api/v1/threads/$th/comments/${newId()}"
      for {
        a <- raw(ok, "{nope")
        b <- raw(ok, "{}")
        c <- raw(ok, """{"body": 5}""")
        d <- raw(s"/api/v1/threads/not-a-uuid/comments/${newId()}", """{"body":"x"}""")
        e <- raw(s"/api/v1/threads/$th/comments/not-a-uuid", """{"body":"x"}""")
        n <- rows(xa)
      } yield {
        List(a, b, c).foreach(r => assertEquals(r.status, Status.BadRequest, r.text))
        List(d, e).foreach(r => assertEquals(r.status, Status.NotFound, r.text))
        assertEquals(n._1, 1L)
      }
    }
  }

  // DELETE ------------------------------------------------------------------------------------------------------

  dbTest("DELETE: 204 for the author, repeat 204; the comment shows as a placeholder; no body") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      val after = newId()
      for {
        _ <- reply(s.app, th, cid, "to delete", Some(s.bob._2.value))
        _ <- reply(s.app, th, after, "stays", Some(s.ann._2.value))
        d1 <- del(s.app, cid, Some(s.bob._2.value))
        d2 <- del(s.app, cid, Some(s.bob._2.value))
        g <- getThread(s.app, th)
      } yield {
        assertEquals(d1.status, Status.NoContent, d1.text)
        assertEquals(d2.status, Status.NoContent, d2.text)
        assertEquals(d1.text, "")
        val cs = g.json.hcursor.downField("comments").focus.flatMap(_.asArray).get
        assertEquals(cs.map(_.hcursor.get[String]("status").toOption.get).toList, List("visible", "deleted", "visible"))
        assert(!g.text.contains("to delete"))
        assertEquals(g.json.hcursor.get[Int]("comment_count"), Right(2))
        noNulls(g)
      }
    }
  }

  dbTest("DELETE: 403 for another user with the exact message; 404 unknown; nothing changes") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      for {
        _ <- reply(s.app, th, cid, "mine", Some(s.bob._2.value))
        n0 <- rows(xa)
        f <- del(s.app, cid, Some(s.ann._2.value))
        nf <- del(s.app, newId(), Some(s.ann._2.value))
        n1 <- rows(xa)
      } yield {
        assertEquals(f.status, Status.Forbidden, f.text)
        assertEquals(f.code, "forbidden")
        assertEquals(f.message, "Only the author can delete this comment")
        assertEquals(nf.status, Status.NotFound, nf.text)
        assertEquals(nf.code, "not_found")
        assertEquals(nf.message, "No comment with that id")
        assertEquals(n0, n1)
      }
    }
  }

  dbTest(
    "DELETE: 401 without or with a garbage cookie, also for an unknown id; 403 for a bad Origin; nothing changes"
  ) { xa =>
    stack(xa).flatMap { case (s, _, opening) =>
      for {
        a <- del(s.app, opening, None)
        b <- del(s.app, opening, Some("garbage"))
        c <- del(s.app, newId(), None)
        d <- del(s.app, opening, Some(s.ann._2.value), origin = None)
        e <- del(s.app, opening, Some(s.ann._2.value), origin = Some("https://evil.example"))
        n <- rows(xa)
      } yield {
        List(a, b, c).foreach { r =>
          assertEquals(r.status, Status.Unauthorized, r.text)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
        }
        assertEquals(d.status, Status.Forbidden, d.text)
        assertEquals(e.status, Status.Forbidden, e.text)
        assertEquals(n, (1L, "visible"))
      }
    }
  }

  dbTest("DELETE: a malformed comment id is the unknown-route 404 (plain app)") { xa =>
    stack(xa).flatMap { case (s, _, _) =>
      send(s.plain, Method.DELETE, "/api/v1/comments/not-a-uuid", None, Some(Origin), Some(s.ann._2.value)).map { r =>
        assertEquals(r.status, Status.NotFound)
      }
    }
  }

  dbTest("deleting the last visible comment: thread GET and PUT replies are 410 afterwards") { xa =>
    stack(xa).flatMap { case (s, th, opening) =>
      for {
        d <- del(s.app, opening, Some(s.ann._2.value))
        g <- getThread(s.app, th)
        p <- reply(s.app, th, newId(), "late", Some(s.bob._2.value))
      } yield {
        assertEquals(d.status, Status.NoContent)
        assertEquals(g.status, Status.Gone, g.text)
        assertEquals(g.message, Removed)
        assertEquals(p.status, Status.Gone, p.text)
        assertEquals(p.message, Removed)
      }
    }
  }

  // B1: a removed thread (410) wins over a taken comment id with different content (409).
  dbTest("PUT reply into a removed thread with a taken comment id and different content: 410, not 409") { xa =>
    stack(xa).flatMap { case (s, th, opening) =>
      val cid = newId()
      for {
        _ <- reply(s.app, th, cid, "lives in the visible thread", Some(s.bob._2.value))
        removed = newId()
        _ <- send(
          s.app,
          Method.PUT,
          s"/api/v1/threads/$removed",
          Some(threadBody("to be removed").noSpaces),
          Some(Origin),
          Some(s.ann._2.value)
        )
        removedOpening <- sql"SELECT id FROM comment WHERE thread_id = $removed".query[UUID].unique.transact(xa)
        _ <- del(s.app, removedOpening, Some(s.ann._2.value))
        n0 <- rows(xa)
        // the id belongs to a comment in another thread, and to the removed thread's own opening comment
        elsewhere <- reply(s.app, removed, cid, "different content", Some(s.bob._2.value))
        own <- reply(s.app, removed, removedOpening, "different content", Some(s.bob._2.value))
        n1 <- rows(xa)
        sanity <- reply(s.app, th, cid, "different content", Some(s.bob._2.value))
      } yield {
        List(elsewhere, own).foreach { r =>
          assertEquals(r.status, Status.Gone, r.text)
          assertEquals(r.code, "gone")
          assertEquals(r.message, Removed)
          noNulls(r)
        }
        assertEquals(n0, n1)
        // in a visible thread the same request is still a conflict
        assertEquals(sanity.status, Status.Conflict, sanity.text)
        assert(opening != cid)
      }
    }
  }

  dbTest("concurrent identical reply PUTs: one 201, the rest 200 with the same body, one new row") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      for {
        rs <- List.fill(5)(()).parTraverse(_ => reply(s.app, th, cid, "racing", Some(s.bob._2.value)))
        n <- rows(xa)
      } yield {
        assertEquals(rs.count(_.status == Status.Created), 1, rs.map(_.text).toString)
        assertEquals(rs.count(_.status == Status.Ok), 4)
        assertEquals(rs.map(_.text).distinct.size, 1)
        assertEquals(n, (2L, "visible,visible"))
      }
    }
  }

  dbTest("the original thread PUT still replays (200) after its opener was deleted while a reply keeps it visible") {
    xa =>
      stack(xa).flatMap { case (s, th, opening) =>
        val original = threadBody().noSpaces
        def putThread(payload: String) =
          send(s.app, Method.PUT, s"/api/v1/threads/$th", Some(payload), Some(Origin), Some(s.ann._2.value))
        for {
          _ <- reply(s.app, th, newId(), "stays visible", Some(s.bob._2.value))
          d <- del(s.app, opening, Some(s.ann._2.value))
          n0 <- rows(xa)
          replay <- putThread(original)
          changed <- putThread(threadBody("the opener's new text").noSpaces)
          g <- getThread(s.app, th)
          n1 <- rows(xa)
        } yield {
          assertEquals(d.status, Status.NoContent, d.text)
          assertEquals(replay.status, Status.Ok, replay.text)
          assertEquals(replay.text, g.text)
          val cs = replay.json.hcursor.downField("comments").focus.flatMap(_.asArray).get
          assertEquals(cs.map(_.hcursor.get[String]("status").toOption.get).toList, List("deleted", "visible"))
          assert(!replay.text.contains("opening"), replay.text)
          assertEquals(changed.status, Status.Conflict, changed.text)
          assertEquals(changed.code, "conflict")
          assertEquals(n1, n0)
          noNulls(replay)
        }
      }
  }

  dbTest("DELETE by another user of a hidden or an already deleted comment is 403, never 410; nothing changes") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val hidden = newId()
      val deleted = newId()
      for {
        _ <- reply(s.app, th, hidden, "will be hidden", Some(s.bob._2.value))
        _ <- reply(s.app, th, deleted, "will be deleted", Some(s.bob._2.value))
        _ <- reply(s.app, th, newId(), "keeps the thread visible", Some(s.bob._2.value))
        _ <- sql"UPDATE comment SET status = 'hidden', hidden_at = $t0 WHERE id = $hidden".update.run.transact(xa)
        _ <- del(s.app, deleted, Some(s.bob._2.value))
        n0 <- rows(xa)
        a <- del(s.app, hidden, Some(s.ann._2.value))
        b <- del(s.app, deleted, Some(s.ann._2.value))
        n1 <- rows(xa)
      } yield {
        List(a, b).foreach { r =>
          assertEquals(r.status, Status.Forbidden, r.text)
          assertEquals(r.code, "forbidden")
          assertEquals(r.message, "Only the author can delete this comment")
        }
        assertEquals(n1, n0)
      }
    }
  }

  dbTest("a deleted account's comment: old session 401, another user 403") { xa =>
    stack(xa).flatMap { case (s, th, _) =>
      val cid = newId()
      for {
        _ <- reply(s.app, th, cid, "bob says", Some(s.bob._2.value))
        au <- s.a.sessions.authenticate(s.bob._2)
        _ <- s.a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
        old <- del(s.app, cid, Some(s.bob._2.value))
        other <- del(s.app, cid, Some(s.ann._2.value))
        g <- getThread(s.app, th)
      } yield {
        assertEquals(old.status, Status.Unauthorized, old.text)
        assertEquals(other.status, Status.Forbidden, other.text)
        val a = g.json.hcursor.downField("comments").downN(1).downField("author")
        assertEquals(a.get[String]("display_name"), Right("deleted user"))
        assertEquals(a.get[Boolean]("deleted"), Right(true))
      }
    }
  }
}
