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

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** B4.8 end to end: sign up, write comments, DELETE /me, then read as an anonymous visitor. Validated against the spec.
  */
class AccountDeletionHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Asm = "GCF_000000001.1"
  private val Seq1 = "NC_000001.1"
  private val IssuedPattern = "^gb_session=([A-Za-z0-9_-]{43});.*$".r

  private def send(
      app: HttpApp[IO],
      method: Method,
      path: String,
      payload: Option[Json] = None,
      cookie: Option[String] = None,
      origin: Boolean = true
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(path))
    val withBody =
      payload.fold(base)(b => base.withEntity(b.noSpaces).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = if (origin) withBody.putHeaders(Header.Raw(ci"Origin", TestApp.Origin)) else withBody
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def invite(a: TestApp.Accounts, email: String): IO[String] =
    a.admin.createInvite(EmailAddress.from(email).fold(e => fail(e.message), identity)).map {
      case InviteResult.Issued(i)  => i.token.value
      case InviteResult.EmailInUse => fail("in use")
    }

  /** Sign up through the HTTP API and return the session cookie value. */
  private def signUp(app: HttpApp[IO], a: TestApp.Accounts, email: String, name: String): IO[String] =
    for {
      token <- invite(a, email)
      r <- send(
        app,
        Method.POST,
        "/api/v1/signup",
        Some(
          Json.obj(
            "invite_token" -> Json.fromString(token),
            "email" -> Json.fromString(email),
            "display_name" -> Json.fromString(name),
            "password" -> Json.fromString(Pw),
            "accept_terms" -> Json.fromBoolean(true)
          )
        )
      )
    } yield {
      assertEquals(r.status, Status.Created, r.text)
      r.cookie.collect { case IssuedPattern(t) => t }.getOrElse(fail(s"no session cookie in ${r.cookie}"))
    }

  private def stack(xa: Transactor[IO]) =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
    } yield (a, ContractValidator.validating(a.app))

  private def thread(start: Long, end: Long, text: String) =
    Json.obj(
      "assembly" -> Json.fromString(Asm),
      "sequence" -> Json.fromString(Seq1),
      "start" -> Json.fromLong(start),
      "end" -> Json.fromLong(end),
      "body" -> Json.fromString(text)
    )

  private def comments(j: Json): List[io.circe.ACursor] =
    j.hcursor.downField("comments").focus.flatMap(_.asArray).get.toList.map(_.hcursor)

  dbTest("sign up, post, DELETE /me: anonymous GET thread and markers show 'deleted user'; old cookie gets 401") { xa =>
    stack(xa).flatMap { case (a, app) =>
      val th = UUID.randomUUID()
      val th2 = UUID.randomUUID()
      val reply = UUID.randomUUID()
      for {
        ann <- signUp(app, a, "ann@example.org", "Ann Lovelace")
        bob <- signUp(app, a, "bob@example.org", "Bob")
        c1 <- send(app, Method.PUT, s"/api/v1/threads/$th", Some(thread(100, 200, "ann opens")), Some(ann))
        c2 <- send(app, Method.PUT, s"/api/v1/threads/$th2", Some(thread(300, 400, "bob opens")), Some(bob))
        rep <- send(
          app,
          Method.PUT,
          s"/api/v1/threads/$th/comments/$reply",
          Some(Json.obj("body" -> Json.fromString("ann replies to herself"))),
          Some(ann)
        )
        bobReply <- send(
          app,
          Method.PUT,
          s"/api/v1/threads/$th/comments/${UUID.randomUUID()}",
          Some(Json.obj("body" -> Json.fromString("bob replies"))),
          Some(bob)
        )
        opening = c1.json.hcursor.downField("comments").downArray.get[String]("id").getOrElse(fail(c1.text))
        beforeOwn <- send(app, Method.GET, s"/api/v1/threads/$th", None, Some(ann))
        del <- send(app, Method.DELETE, "/api/v1/me", Some(Json.obj("password" -> Json.fromString(Pw))), Some(ann))
        anon <- send(app, Method.GET, s"/api/v1/threads/$th")
        asBob <- send(app, Method.GET, s"/api/v1/threads/$th", None, Some(bob))
        oldCookie <- send(app, Method.GET, s"/api/v1/threads/$th", None, Some(ann))
        mk <- send(app, Method.GET, s"/api/v1/assemblies/$Asm/markers?seq=$Seq1&start=0&end=5000")
        delOpening <- send(app, Method.DELETE, s"/api/v1/comments/$opening", None, Some(ann))
        delByBob <- send(app, Method.DELETE, s"/api/v1/comments/$opening", None, Some(bob))
        delReply <- send(app, Method.DELETE, s"/api/v1/comments/$reply", None, Some(ann))
        afterDelete <- send(app, Method.GET, s"/api/v1/threads/$th")
      } yield {
        assertEquals(
          List(c1, c2, rep, bobReply).map(_.status),
          List(Status.Created, Status.Created, Status.Created, Status.Created)
        )
        assertEquals(beforeOwn.status, Status.Ok, beforeOwn.text)
        assertEquals(comments(beforeOwn.json).map(_.get[Boolean]("mine")), List(Right(true), Right(true), Right(false)))
        assertEquals(del.status, Status.NoContent, del.text)

        assertEquals(anon.status, Status.Ok, anon.text)
        val cs = comments(anon.json)
        assertEquals(cs.size, 3)
        assertEquals(anon.json.hcursor.get[Int]("comment_count"), Right(3))
        for (c <- cs.take(2)) {
          assertEquals(c.downField("author").get[String]("display_name"), Right("deleted user"))
          assertEquals(c.downField("author").get[Boolean]("deleted"), Right(true))
          assertEquals(c.get[String]("status"), Right("visible"))
          assertEquals(c.get[Boolean]("mine"), Right(false))
        }
        assertEquals(
          cs.map(_.get[String]("body")),
          List(Right("ann opens"), Right("ann replies to herself"), Right("bob replies"))
        )
        assertEquals(cs(2).downField("author").get[String]("display_name"), Right("Bob"))
        assertEquals(cs(2).downField("author").get[Boolean]("deleted"), Right(false))

        // Other viewers see the same, with mine only on their own comment.
        assertEquals(comments(asBob.json).map(_.get[Boolean]("mine")), List(Right(false), Right(false), Right(true)))
        // The old cookie is now anonymous for reads (optional auth), so mine is false everywhere.
        assertEquals(oldCookie.status, Status.Ok, oldCookie.text)
        assertEquals(oldCookie.text, anon.text)

        // Markers: both threads, the deleted user as preview author of hers.
        assertEquals(mk.status, Status.Ok, mk.text)
        val ts = mk.json.hcursor.downField("threads").focus.flatMap(_.asArray).get.toList.map(_.hcursor)
        assertEquals(ts.map(_.get[String]("id")), List(Right(th.toString), Right(th2.toString)))
        assertEquals(ts(0).downField("author").get[String]("display_name"), Right("deleted user"))
        assertEquals(ts(0).downField("author").get[Boolean]("deleted"), Right(true))
        assertEquals(ts(0).get[String]("preview"), Right("ann opens"))
        assertEquals(ts(1).downField("author").get[String]("display_name"), Right("Bob"))
        assertEquals(ts(1).downField("author").get[Boolean]("deleted"), Right(false))
        assert(
          !mk.text.contains("Ann Lovelace") && !anon.text.contains("Ann Lovelace") && !anon.text.contains(
            "ann@example.org"
          )
        )

        // Nobody can delete the deleted user's comments.
        assertEquals(delOpening.status, Status.Unauthorized, delOpening.text)
        assertEquals(delReply.status, Status.Unauthorized, delReply.text)
        assertEquals(delOpening.json.hcursor.downField("error").get[String]("message"), Right("Not signed in"))
        assertEquals(delByBob.status, Status.Forbidden, delByBob.text)
        assertEquals(
          delByBob.json.hcursor.downField("error").get[String]("message"),
          Right("Only the author can delete this comment")
        )
        assertEquals(afterDelete.text, anon.text)
      }
    }
  }

  private val Email = "ann@example.org"
  private val Name = "Ann Lovelace"

  /** Ann signs up through an invite, opens a thread, replies and edits the reply, fails one login, then deletes
    * herself.
    */
  private def annLeaves(app: HttpApp[IO], a: TestApp.Accounts): IO[(UUID, UUID)] = {
    val th = UUID.randomUUID()
    val reply = UUID.randomUUID()
    for {
      ann <- signUp(app, a, Email, Name)
      c <- send(app, Method.PUT, s"/api/v1/threads/$th", Some(thread(100, 200, "ann opens")), Some(ann))
      r <- send(
        app,
        Method.PUT,
        s"/api/v1/threads/$th/comments/$reply",
        Some(Json.obj("body" -> Json.fromString("first draft"))),
        Some(ann)
      )
      e <- send(
        app,
        Method.PATCH,
        s"/api/v1/comments/$reply",
        Some(Json.obj("body" -> Json.fromString("second draft"), "expected_revision" -> Json.fromInt(1))),
        Some(ann)
      )
      failed <- send(
        app,
        Method.POST,
        "/api/v1/login",
        Some(Json.obj("email" -> Json.fromString(Email), "password" -> Json.fromString("not the password at all")))
      )
      del <- send(app, Method.DELETE, "/api/v1/me", Some(Json.obj("password" -> Json.fromString(Pw))), Some(ann))
    } yield {
      assertEquals(List(c, r).map(_.status), List(Status.Created, Status.Created))
      assertEquals(e.status, Status.Ok, e.text)
      assertEquals(failed.status, Status.Unauthorized, failed.text)
      assertEquals(del.status, Status.NoContent, del.text)
      (th, reply)
    }
  }

  dbTest("after DELETE /me an anonymous reader sees her edit history and thread list without her name or email") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        ids <- annLeaves(app, a)
        (th, reply) = ids
        revs <- send(app, Method.GET, s"/api/v1/comments/$reply/revisions")
        list <- send(app, Method.GET, s"/api/v1/assemblies/$Asm/threads")
        g <- send(app, Method.GET, s"/api/v1/threads/$th")
      } yield {
        assertEquals(revs.status, Status.Ok, revs.text)
        val bodies = revs.json.hcursor
          .downField("revisions")
          .focus
          .flatMap(_.asArray)
          .get
          .toList
          .map(_.hcursor.get[String]("body").toOption.get)
        assertEquals(bodies.toSet, Set("first draft", "second draft"))
        assertEquals(list.status, Status.Ok, list.text)
        val t = list.json.hcursor.downField("threads").downArray
        assertEquals(t.get[String]("id"), Right(th.toString))
        assertEquals(t.downField("author").get[String]("display_name"), Right("deleted user"))
        assertEquals(t.downField("author").get[Boolean]("deleted"), Right(true))
        List(revs, list, g).foreach { r =>
          assert(!r.text.contains("Ann Lovelace") && !r.text.contains("ann@example.org"), r.text)
        }
      }
    }
  }

  dbTest("after the whole HTTP flow no text or varchar column in any table holds her email or display name") { xa =>
    stack(xa).flatMap { case (a, app) =>
      for {
        _ <- annLeaves(app, a)
        cols <- sql"""SELECT table_name, column_name FROM information_schema.columns
                      WHERE table_schema = 'public' AND data_type IN ('text', 'character varying')"""
          .query[(String, String)]
          .to[List]
          .transact(xa)
        hits <- cols.traverse { case (t, c) =>
          doobie.Fragment
            .const(s"""SELECT count(*) FROM "$t" WHERE "$c" ILIKE '%ann@example%' OR "$c" ILIKE '%Lovelace%'""")
            .query[Long]
            .unique
            .transact(xa)
            .map(k => (t, c, k))
        }
        revRows <- sql"SELECT count(*) FROM comment_revision".query[Long].unique.transact(xa)
      } yield {
        val tables = cols.map(_._1).toSet
        assert(
          Set("app_user", "comment", "thread", "comment_revision", "login_failure").subsetOf(tables),
          tables.toString
        )
        assertEquals(revRows, 1L) // the scan covers a table that has rows
        assertEquals(hits.filter(_._3 > 0), Nil)
      }
    }
  }
}
