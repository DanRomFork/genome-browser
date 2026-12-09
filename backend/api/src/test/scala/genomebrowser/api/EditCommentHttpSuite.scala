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

private[api] final case class EditStack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    ann: String,
    bob: String,
    bobToken: SecretToken,
    th: UUID,
    opening: UUID,
    openingReq: String
)

/** PATCH /comments/{cid}, every documented exchange validated against openapi.yaml. */
class EditCommentHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Asm = "GCF_000000001.1"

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

  private def editJson(text: String, rev: Long): Json =
    Json.obj("body" -> Json.fromString(text), "expected_revision" -> Json.fromLong(rev))

  private def patchRaw(
      app: HttpApp[IO],
      cid: String,
      payload: String,
      cookie: Option[String],
      origin: Option[String] = Some(Origin)
  ) = send(app, Method.PATCH, s"/api/v1/comments/$cid", Some(payload), origin, cookie)

  private def edit(
      app: HttpApp[IO],
      cid: UUID,
      text: String,
      rev: Long,
      cookie: Option[String],
      origin: Option[String] = Some(Origin)
  ) = patchRaw(app, cid.toString, editJson(text, rev).noSpaces, cookie, origin)

  private def threadBody(text: String) =
    Json.obj(
      "assembly" -> Json.fromString(Asm),
      "sequence" -> Json.fromString("NC_000001.1"),
      "start" -> Json.fromLong(100),
      "end" -> Json.fromLong(200),
      "body" -> Json.fromString(text)
    )

  private def putThread(app: HttpApp[IO], th: UUID, text: String, cookie: String) =
    send(app, Method.PUT, s"/api/v1/threads/$th", Some(threadBody(text).noSpaces), Some(Origin), Some(cookie))

  private def replyBody(text: String) = Json.obj("body" -> Json.fromString(text)).noSpaces

  private def putReply(app: HttpApp[IO], th: UUID, cid: UUID, text: String, cookie: String) =
    send(app, Method.PUT, s"/api/v1/threads/$th/comments/$cid", Some(replyBody(text)), Some(Origin), Some(cookie))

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

  /** Ann opens a thread with "opening". */
  private def stack(xa: Transactor[IO]): IO[EditStack] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
      app = ContractValidator.validating(a.app)
      th = newId()
      r <- putThread(app, th, "opening", ann._2.value)
      _ = assertEquals(r.status, Status.Created, r.text)
      opening = r.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
    } yield EditStack(a, app, a.app, ann._2.value, bob._2.value, bob._2, th, opening, threadBody("opening").noSpaces)

  private def noNulls(r: AccountsRes): Unit = assert(!r.text.contains("null"), s"null in ${r.text}")

  private def comments(j: Json): Vector[Json] = j.hcursor.downField("comments").focus.flatMap(_.asArray).get

  private def state(xa: Transactor[IO], cid: UUID): IO[(String, Int, Boolean, Long)] =
    sql"""SELECT body, revision, edited_at IS NOT NULL,
                 (SELECT count(*) FROM comment_revision WHERE comment_id = $cid)
          FROM comment WHERE id = $cid""".query[(String, Int, Boolean, Long)].unique.transact(xa)

  private def previewOf(r: AccountsRes, key: String): String =
    r.json.hcursor.downField(key).downArray.get[String]("preview").fold(e => fail(e.toString), identity)

  // 200 ---------------------------------------------------------------------------------------------------------

  dbTest("200 Edited: revision 2, edited_at = now, new body, mine; no null; history row written") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- s.a.clock.update(_.plusSeconds(90))
        r <- edit(s.app, s.opening, "opening, edited", 1, Some(s.ann))
        st <- state(xa, s.opening)
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        noNulls(r)
        val c = r.json.hcursor
        assertEquals(c.get[String]("id"), Right(s.opening.toString))
        assertEquals(c.get[String]("status"), Right("visible"))
        assertEquals(c.get[String]("body"), Right("opening, edited"))
        assertEquals(c.get[Int]("revision"), Right(2))
        assertEquals(c.get[Instant]("edited_at"), Right(t0.plusSeconds(90)))
        assertEquals(c.get[Instant]("created_at"), Right(t0))
        assertEquals(c.get[Boolean]("mine"), Right(true))
        assertEquals(c.downField("author").get[String]("display_name"), Right("Ann"))
        assertEquals(st, ("opening, edited", 2, true, 1L))
      }
    }
  }

  dbTest("a reply can be edited, twice in a row; revisions 2 and 3") { xa =>
    stack(xa).flatMap { s =>
      val cid = newId()
      for {
        _ <- putReply(s.app, s.th, cid, "r1", s.bob)
        a <- edit(s.app, cid, "r2", 1, Some(s.bob))
        b <- edit(s.app, cid, "r3", 2, Some(s.bob))
        st <- state(xa, cid)
      } yield {
        assertEquals(a.json.hcursor.get[Int]("revision"), Right(2))
        assertEquals(b.status, Status.Ok, b.text)
        assertEquals(b.json.hcursor.get[Int]("revision"), Right(3))
        assertEquals(st, ("r3", 3, true, 2L))
      }
    }
  }

  dbTest("200 Unchanged: same body at the current or any other revision returns the comment, writes nothing") { xa =>
    stack(xa).flatMap { s =>
      for {
        e1 <- edit(s.app, s.opening, "v2", 1, Some(s.ann))
        _ <- s.a.clock.update(_.plusSeconds(500))
        same <- edit(s.app, s.opening, "v2", 1, Some(s.ann)) // repeated request: stale revision
        cur <- edit(s.app, s.opening, "v2", 2, Some(s.ann))
        future <- edit(s.app, s.opening, "v2", 99, Some(s.ann))
        st <- state(xa, s.opening)
      } yield {
        assertEquals(e1.status, Status.Ok)
        List(same, cur, future).foreach { r =>
          assertEquals(r.status, Status.Ok, r.text)
          assertEquals(r.text, e1.text)
        }
        assertEquals(st, ("v2", 2, true, 1L))
      }
    }
  }

  dbTest("unchanged first save of the original body: 200 with revision 1 and no edited_at, nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        r <- edit(s.app, s.opening, "opening", 1, Some(s.ann))
        st <- state(xa, s.opening)
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(r.json.hcursor.get[Int]("revision"), Right(1))
        assert(r.json.asObject.get("edited_at").isEmpty, r.text)
        assertEquals(st, ("opening", 1, false, 0L))
      }
    }
  }

  dbTest("a body of exactly 10,000 code points (astral) is accepted") { xa =>
    stack(xa).flatMap { s =>
      val big = "🧬" * 10000 // DNA emoji, 20,000 UTF-16 units
      for {
        r <- edit(s.app, s.opening, big, 1, Some(s.ann))
      } yield {
        assertEquals(r.status, Status.Ok, r.text.take(300))
        assertEquals(r.json.hcursor.get[String]("body"), Right(big))
      }
    }
  }

  dbTest("unknown request fields are ignored by the server (plain app)") { xa =>
    stack(xa).flatMap { s =>
      val payload = editJson("with extra", 1).deepMerge(Json.obj("extra" -> Json.fromInt(1))).noSpaces
      for {
        r <- patchRaw(s.plain, s.opening.toString, payload, Some(s.ann))
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(r.json.hcursor.get[Int]("revision"), Right(2))
      }
    }
  }

  // 409 ---------------------------------------------------------------------------------------------------------

  dbTest("409 conflict for an old and a future revision; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- edit(s.app, s.opening, "v2", 1, Some(s.ann))
        old <- edit(s.app, s.opening, "other", 1, Some(s.ann))
        future <- edit(s.app, s.opening, "other", 3, Some(s.ann))
        st <- state(xa, s.opening)
      } yield {
        List(old, future).foreach { r =>
          assertEquals(r.status, Status.Conflict, r.text)
          assertEquals(r.code, "conflict")
          noNulls(r)
        }
        assertEquals(st, ("v2", 2, true, 1L))
      }
    }
  }

  // 403 / 404 / 410 / 401 ---------------------------------------------------------------------------------------

  dbTest("403 for another user's comment with the exact message; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        r <- edit(s.app, s.opening, "hijack", 1, Some(s.bob))
        same <- edit(s.app, s.opening, "opening", 1, Some(s.bob)) // even an identical body
        st <- state(xa, s.opening)
      } yield {
        List(r, same).foreach { x =>
          assertEquals(x.status, Status.Forbidden, x.text)
          assertEquals(x.code, "forbidden")
          assertEquals(x.message, "Only the author can edit this comment")
        }
        assertEquals(st, ("opening", 1, false, 0L))
      }
    }
  }

  dbTest("403 for another user editing a deleted account's comment; nothing written") { xa =>
    stack(xa).flatMap { s =>
      val cid = newId()
      for {
        _ <- putReply(s.app, s.th, cid, "bob says", s.bob)
        au <- s.a.sessions.authenticate(s.bobToken)
        _ <- s.a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
        r <- edit(s.app, cid, "hijack", 1, Some(s.ann))
        same <- edit(s.app, cid, "bob says", 1, Some(s.ann))
        st <- state(xa, cid)
        g <- getThread(s.app, s.th)
      } yield {
        List(r, same).foreach { x =>
          assertEquals(x.status, Status.Forbidden, x.text)
          assertEquals(x.code, "forbidden")
          assertEquals(x.message, "Only the author can edit this comment")
        }
        assertEquals(st, ("bob says", 1, false, 0L))
        assertEquals(
          g.json.hcursor.downField("comments").downN(1).downField("author").get[String]("display_name"),
          Right("deleted user")
        )
      }
    }
  }

  dbTest("404 for an unknown comment id; a malformed id is the unknown-route 404 (plain app)") { xa =>
    stack(xa).flatMap { s =>
      for {
        r <- edit(s.app, newId(), "x", 1, Some(s.ann))
        bad <- patchRaw(s.plain, "not-a-uuid", editJson("x", 1).noSpaces, Some(s.ann))
      } yield {
        assertEquals(r.status, Status.NotFound, r.text)
        assertEquals(r.code, "not_found")
        assertEquals(r.message, "No comment with that id")
        assertEquals(bad.status, Status.NotFound)
      }
    }
  }

  dbTest("410 gone for a deleted comment, a hidden comment, and a comment in a removed thread") { xa =>
    stack(xa).flatMap { s =>
      val reply1 = newId()
      val reply2 = newId()
      val th2 = newId()
      for {
        _ <- putReply(s.app, s.th, reply1, "to delete", s.bob)
        _ <- putReply(s.app, s.th, reply2, "to hide", s.bob)
        _ <- send(s.app, Method.DELETE, s"/api/v1/comments/$reply1", None, Some(Origin), Some(s.bob))
        _ <- sql"UPDATE comment SET status = 'hidden', hidden_at = $t0 WHERE id = $reply2".update.run.transact(xa)
        // a second thread whose only comment is deleted (thread removed)
        t2 <- putThread(s.app, th2, "lonely", s.bob)
        c2 = t2.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
        _ <- send(s.app, Method.DELETE, s"/api/v1/comments/$c2", None, Some(Origin), Some(s.bob))
        d <- edit(s.app, reply1, "new", 1, Some(s.bob))
        h <- edit(s.app, reply2, "new", 1, Some(s.bob))
        rt <- edit(s.app, c2, "new", 1, Some(s.bob))
        dSame <- edit(s.app, reply1, "to delete", 1, Some(s.bob))
      } yield {
        List(d, h, rt, dSame).foreach { r =>
          assertEquals(r.status, Status.Gone, r.text)
          assertEquals(r.code, "gone")
          assert(!r.text.contains("to hide") && !r.text.contains("to delete"), r.text)
        }
      }
    }
  }

  dbTest("410 for a comment in a hidden thread") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- sql"UPDATE comment SET status = 'hidden', hidden_at = $t0 WHERE thread_id = ${s.th}".update.run
          .transact(xa)
        _ <-
          sql"UPDATE thread SET status = 'hidden', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = ${s.th}".update.run
            .transact(xa)
        r <- edit(s.app, s.opening, "new", 1, Some(s.ann))
      } yield assertEquals(r.status, Status.Gone, r.text)
    }
  }

  dbTest("401 without a cookie, with a garbage cookie, also for an unknown id; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        a <- edit(s.app, s.opening, "x", 1, None)
        b <- edit(s.app, s.opening, "x", 1, Some("garbage"))
        c <- edit(s.app, newId(), "x", 1, None)
        st <- state(xa, s.opening)
      } yield {
        List(a, b, c).foreach { r =>
          assertEquals(r.status, Status.Unauthorized, r.text)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
        }
        assertEquals(st, ("opening", 1, false, 0L))
      }
    }
  }

  dbTest("401 for a session of a deleted account") { xa =>
    stack(xa).flatMap { s =>
      for {
        au <- s.a.sessions.authenticate(s.bobToken)
        _ <- s.a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
        r <- edit(s.app, s.opening, "x", 1, Some(s.bob))
      } yield assertEquals(r.status, Status.Unauthorized, r.text)
    }
  }

  dbTest("403 Origin missing, null, foreign, http variant; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        rs <- List(None, Some("null"), Some("https://evil.example"), Some("http://localhost"))
          .traverse(o => edit(s.app, s.opening, "x", 1, Some(s.ann), o))
        st <- state(xa, s.opening)
      } yield {
        rs.foreach { r =>
          assertEquals(r.status, Status.Forbidden, r.text)
          assertEquals(r.message, "Origin not allowed")
        }
        assertEquals(st, ("opening", 1, false, 0L))
      }
    }
  }

  // 400 ---------------------------------------------------------------------------------------------------------

  private val invalid: List[(String, String, Long, String)] = List(
    ("an empty body", "", 1L, "body"),
    ("a whitespace-only body", "  \n\t ", 1L, "body"),
    ("10,001 characters", "a" * 10001, 1L, "10"),
    ("10,001 astral code points", "🧬" * 10001, 1L, "10"),
    ("expected_revision 0", "fine", 0L, "revision"),
    ("a negative expected_revision", "fine", -5L, "revision"),
    ("Int.MinValue expected_revision", "fine", Int.MinValue.toLong, "revision")
  )

  invalid.foreach { case (name, text, rev, expected) =>
    dbTest(s"400 invalid_request for $name; nothing written") { xa =>
      stack(xa).flatMap { s =>
        for {
          r <- edit(s.app, s.opening, text, rev, Some(s.ann))
          st <- state(xa, s.opening)
        } yield {
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assert(r.message.toLowerCase.contains(expected), r.message)
          assertEquals(st, ("opening", 1, false, 0L))
        }
      }
    }
  }

  dbTest("400 with both a blank body and revision 0 joins two messages") { xa =>
    stack(xa).flatMap { s =>
      for {
        r <- edit(s.app, s.opening, "", 0, Some(s.ann))
      } yield {
        assertEquals(r.status, Status.BadRequest, r.text)
        assertEquals(r.code, "invalid_request")
        assert(r.message.contains(";"), r.message)
        assert(r.message.toLowerCase.contains("body") && r.message.toLowerCase.contains("revision"), r.message)
      }
    }
  }

  dbTest("400 (ErrorMapping) for malformed JSON, missing fields, int32 overflow, wrong shapes (plain app)") { xa =>
    stack(xa).flatMap { s =>
      val bodies = List(
        "{nope",
        "",
        "{}",
        """{"body":"x"}""",
        """{"expected_revision":1}""",
        """{"body":"x","expected_revision":2147483648}""",
        """{"body":"x","expected_revision":-2147483649}""",
        """{"body":"x","expected_revision":1.5}""",
        """{"body":"x","expected_revision":null}""",
        """{"body":5,"expected_revision":1}""",
        """{"body":null,"expected_revision":1}""",
        """["x",1]""",
        "null"
      )
      for {
        rs <- bodies.traverse(b => patchRaw(s.plain, s.opening.toString, b, Some(s.ann)))
        st <- state(xa, s.opening)
      } yield {
        bodies.zip(rs).foreach { case (b, r) =>
          assertEquals(r.status, Status.BadRequest, s"$b -> ${r.text}")
          assertEquals(r.code, "invalid_request", b)
        }
        assertEquals(st, ("opening", 1, false, 0L))
      }
    }
  }

  // Response shape ----------------------------------------------------------------------------------------------

  dbTest("revision and edited_at in GET thread, PUT thread, reply; placeholders have neither; no null") { xa =>
    stack(xa).flatMap { s =>
      val r1 = newId()
      val r2 = newId()
      for {
        put2 <- putThread(s.app, s.th, "opening", s.ann) // replay: 200
        rep <- putReply(s.app, s.th, r1, "will edit", s.bob)
        _ <- putReply(s.app, s.th, r2, "will delete", s.bob)
        _ <- putReply(s.app, s.th, newId(), "stays", s.ann)
        _ <- s.a.clock.update(_.plusSeconds(10))
        _ <- edit(s.app, r1, "edited", 1, Some(s.bob))
        _ <- send(s.app, Method.DELETE, s"/api/v1/comments/$r2", None, Some(Origin), Some(s.bob))
        g <- getThread(s.app, s.th)
        gMine <- send(s.app, Method.GET, s"/api/v1/threads/${s.th}", None, None, Some(s.bob))
      } yield {
        assertEquals(put2.status, Status.Ok)
        assertEquals(comments(put2.json).head.hcursor.get[Int]("revision"), Right(1))
        assert(comments(put2.json).head.asObject.get("edited_at").isEmpty)
        assertEquals(rep.status, Status.Created, rep.text)
        assertEquals(rep.json.hcursor.get[Int]("revision"), Right(1))
        assert(rep.json.asObject.get("edited_at").isEmpty, rep.text)
        List(g, gMine, put2, rep).foreach(noNulls)
        val cs = comments(g.json)
        assertEquals(cs.size, 4)
        val opening = cs(0).hcursor
        assertEquals(opening.get[Int]("revision"), Right(1))
        assert(cs(0).asObject.get("edited_at").isEmpty)
        val edited = cs(1).hcursor
        assertEquals(edited.get[String]("body"), Right("edited"))
        assertEquals(edited.get[Int]("revision"), Right(2))
        assertEquals(edited.get[Instant]("edited_at"), Right(t0.plusSeconds(10)))
        val gone = cs(2).asObject.get
        assertEquals(cs(2).hcursor.get[String]("status"), Right("deleted"))
        assert(!gone.contains("revision") && !gone.contains("edited_at") && !gone.contains("body"), cs(2).noSpaces)
        assertEquals(comments(gMine.json)(1).hcursor.get[Boolean]("mine"), Right(true))
      }
    }
  }

  dbTest("GET thread, markers and thread list show the new text after editing the opening comment") { xa =>
    stack(xa).flatMap { s =>
      val markers = s"/api/v1/assemblies/$Asm/markers?seq=NC_000001.1&start=0&end=5000"
      val list = s"/api/v1/assemblies/$Asm/threads"
      for {
        _ <- s.a.clock.update(_.plusSeconds(10))
        r <- edit(s.app, s.opening, "brand new text", 1, Some(s.ann))
        g <- getThread(s.app, s.th)
        m <- send(s.app, Method.GET, markers, None, None, None)
        l <- send(s.app, Method.GET, list, None, None, None)
        gAct <- IO.pure(g.json.hcursor.get[Instant]("last_activity_at"))
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(comments(g.json).head.hcursor.get[String]("body"), Right("brand new text"))
        assertEquals(m.status, Status.Ok, m.text)
        assertEquals(previewOf(m, "threads"), "brand new text")
        assertEquals(previewOf(l, "threads"), "brand new text")
        assertEquals(gAct, Right(t0)) // an edit is not activity
        assertEquals(g.json.hcursor.get[Int]("comment_count"), Right(1))
      }
    }
  }

  dbTest("editing a reply does not change the preview") { xa =>
    stack(xa).flatMap { s =>
      val cid = newId()
      val markers = s"/api/v1/assemblies/$Asm/markers?seq=NC_000001.1&start=0&end=5000"
      for {
        _ <- putReply(s.app, s.th, cid, "reply", s.bob)
        _ <- edit(s.app, cid, "reply edited", 1, Some(s.bob))
        m <- send(s.app, Method.GET, markers, None, None, None)
      } yield assertEquals(previewOf(m, "threads"), "opening")
    }
  }

  // Replay ------------------------------------------------------------------------------------------------------

  dbTest("after editing, the original PUT thread / reply replays as 200 and the edited text is a 409") { xa =>
    stack(xa).flatMap { s =>
      val cid = newId()
      for {
        rep <- putReply(s.app, s.th, cid, "first", s.bob)
        _ <- edit(s.app, s.opening, "opening v2", 1, Some(s.ann))
        _ <- edit(s.app, cid, "first v2", 1, Some(s.bob))
        thReplay <- send(s.app, Method.PUT, s"/api/v1/threads/${s.th}", Some(s.openingReq), Some(Origin), Some(s.ann))
        thEdited <- putThread(s.app, s.th, "opening v2", s.ann)
        repReplay <- putReply(s.app, s.th, cid, "first", s.bob)
        repEdited <- putReply(s.app, s.th, cid, "first v2", s.bob)
        st <- state(xa, cid)
      } yield {
        assertEquals(rep.status, Status.Created)
        assertEquals(thReplay.status, Status.Ok, thReplay.text)
        assertEquals(thEdited.status, Status.Conflict, thEdited.text)
        assertEquals(repReplay.status, Status.Ok, repReplay.text)
        assertEquals(repEdited.status, Status.Conflict, repEdited.text)
        assertEquals(thEdited.code, "conflict")
        assertEquals(st._1, "first v2") // replays did not revert the edit
        assertEquals(st._2, 2)
      }
    }
  }

  // Rate limit --------------------------------------------------------------------------------------------------

  dbTest("edits are not rate limited: at the 20/hour new-comment limit PATCH still works") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- (1 to 19).toList.traverse_ { i =>
          s.a.clock.update(_.plusSeconds(1)) *>
            putReply(s.app, s.th, newId(), s"reply $i", s.ann).map(r => assertEquals(r.status, Status.Created))
        }
        blocked <- putReply(s.app, s.th, newId(), "one too many", s.ann)
        e1 <- edit(s.app, s.opening, "v2", 1, Some(s.ann))
        e2 <- edit(s.app, s.opening, "v3", 2, Some(s.ann))
        e3 <- edit(s.app, s.opening, "v4", 3, Some(s.ann))
      } yield {
        assertEquals(blocked.status, Status.TooManyRequests)
        List(e1, e2, e3).foreach(r => assertEquals(r.status, Status.Ok, r.text))
        assertEquals(e3.json.hcursor.get[Int]("revision"), Right(4))
      }
    }
  }
}
