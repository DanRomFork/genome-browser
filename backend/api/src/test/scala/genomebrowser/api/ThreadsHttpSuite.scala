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

private[api] final case class Stack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    ann: (User, SecretToken),
    bob: (User, SecretToken)
)

/** GET and PUT /threads/{id}; every documented exchange is validated against openapi.yaml. */
class ThreadsHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Asm = "GCF_000000001.1"
  private val Seq1 = "NC_000001.1"
  private val Set1 = "ncbi-refseq-test1"
  private val Removed = "This thread has been removed"

  private def path(id: UUID) = s"/api/v1/threads/$id"

  private def newId() = UUID.randomUUID()

  private def body(
      assembly: String = Asm,
      sequence: String = Seq1,
      start: Long = 100,
      end: Long = 200,
      text: String = "Is this exon real?",
      feature: Option[Json] = None
  ): Json =
    Json.fromFields(
      List(
        "assembly" -> Json.fromString(assembly),
        "sequence" -> Json.fromString(sequence),
        "start" -> Json.fromLong(start),
        "end" -> Json.fromLong(end),
        "body" -> Json.fromString(text)
      ) ++ feature.map("feature_context" -> _)
    )

  private def feature(
      set: String = Set1,
      id: String = "rna-XM_900001.1",
      part: String = "exon"
  ): Json =
    Json.obj(
      "annotation_set_id" -> Json.fromString(set),
      "feature_id" -> Json.fromString(id),
      "part" -> Json.fromString(part)
    )

  // Exon 2 of rna-XM_900001.1 in the tiny annotation.
  private val ExonStart = 600L
  private val ExonEnd = 800L
  private val ExonLabel = "exon 2 of transcript XM_900001.1 (gene orxA)"

  private def send(
      app: HttpApp[IO],
      method: Method,
      p: String,
      payload: Option[String] = None,
      origin: Option[String] = Some(Origin),
      cookie: Option[String] = None
  ): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(p))
    val withBody =
      payload.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = origin.fold(withBody)(o => withBody.putHeaders(Header.Raw(ci"Origin", o)))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def put(
      app: HttpApp[IO],
      id: UUID,
      payload: Json,
      cookie: Option[String],
      origin: Option[String] = Some(Origin)
  ) = send(app, Method.PUT, path(id), Some(payload.noSpaces), origin, cookie)

  private def get(app: HttpApp[IO], id: UUID, cookie: Option[String] = None) =
    send(app, Method.GET, path(id), None, None, cookie)

  private def stack(xa: Transactor[IO]): IO[Stack] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
    } yield Stack(a, ContractValidator.validating(a.app), a.app, ann, bob)

  private def user(a: TestApp.Accounts, address: String, name: String): IO[(User, SecretToken)] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(address).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount
        .from(token.value, address, name, Pw, acceptTerms = true)
        .fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(u, s) => (u, s)
      case other                       => fail(s"$other")
    }

  private def counts(xa: Transactor[IO]): IO[(Long, Long, Long)] =
    (
      sql"SELECT count(*) FROM thread".query[Long].unique,
      sql"SELECT count(*) FROM anchor_version".query[Long].unique,
      sql"SELECT count(*) FROM comment".query[Long].unique
    ).tupled.transact(xa)

  private def remove(xa: Transactor[IO], id: UUID, status: String): IO[Unit] = {
    val now = t0
    (status match {
      case "deleted" => sql"UPDATE comment SET status = 'deleted', deleted_at = $now WHERE thread_id = $id".update.run
      case _         => sql"UPDATE comment SET status = 'hidden', hidden_at = $now WHERE thread_id = $id".update.run
    }) *> sql"""UPDATE thread SET status = $status, comment_count = 0, preview = NULL, preview_author_id = NULL
                WHERE id = $id""".update.run
  }.transact(xa).void

  private def addComment(xa: Transactor[IO], thread: UUID, author: User, text: String, status: String): IO[UUID] = {
    val id = newId()
    val now = t0.plusSeconds(60)
    val del = Option.when(status == "deleted")(now)
    val hid = Option.when(status == "hidden")(now)
    (sql"""INSERT INTO comment (id, thread_id, author_id, body, status, created_at, hidden_at, deleted_at)
           VALUES ($id, $thread, ${author.id.value}, $text, $status, $now, $hid, $del)""".update.run *>
      sql"""UPDATE thread SET comment_count = (SELECT count(*) FROM comment WHERE thread_id = $thread AND status = 'visible')
            WHERE id = $thread""".update.run).transact(xa).as(id)
  }

  private def noNulls(r: AccountsRes): Unit =
    assert(!r.text.contains("null"), s"null in ${r.text}")

  private def ok(r: AccountsRes, status: Status): Json = {
    assertEquals(r.status, status, r.text)
    r.json
  }

  private def authors(j: Json): List[Json] = j.hcursor.downField("comments").focus.flatMap(_.asArray).get.toList

  // PUT ---------------------------------------------------------------------------------------------------------

  dbTest("PUT 201 with the full Thread body; same request again 200 with an identical body; one set of rows") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      val req = body(sequence = "chr1", start = ExonStart, end = ExonEnd, feature = Some(feature()))
      for {
        r1 <- put(s.app, id, req, Some(s.ann._2.value))
        r2 <- put(s.app, id, req, Some(s.ann._2.value))
        n <- counts(xa)
      } yield {
        val j = ok(r1, Status.Created)
        assertEquals(ok(r2, Status.Ok), j)
        assertEquals(r2.text, r1.text)
        val c = j.hcursor
        assertEquals(c.get[String]("id"), Right(id.toString))
        assertEquals(c.get[String]("assembly"), Right(Asm))
        assertEquals(c.get[String]("sequence"), Right(Seq1)) // alias resolved to the canonical name
        assertEquals((c.get[Long]("start"), c.get[Long]("end")), (Right(ExonStart), Right(ExonEnd)))
        assertEquals(c.get[Int]("comment_count"), Right(1))
        assertEquals(c.downField("feature_context").get[String]("label"), Right(ExonLabel))
        assertEquals(c.downField("feature_context").get[String]("part"), Right("exon"))
        assertEquals(c.downField("feature_context").get[String]("feature_id"), Right("rna-XM_900001.1"))
        assertEquals(c.downField("feature_context").get[String]("annotation_set_id"), Right(Set1))
        val first = authors(j).head.hcursor
        assertEquals(first.get[String]("status"), Right("visible"))
        assertEquals(first.get[String]("body"), Right("Is this exon real?"))
        assertEquals(first.get[Boolean]("mine"), Right(true))
        assertEquals(first.downField("author").get[String]("display_name"), Right("Ann"))
        assertEquals(first.downField("author").get[Boolean]("deleted"), Right(false))
        assertEquals(n, (1L, 1L, 1L))
        noNulls(r1)
      }
    }
  }

  dbTest("PUT without feature_context omits the field; no null anywhere in comments responses") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      for {
        r1 <- put(s.app, id, body(), Some(s.ann._2.value))
        r2 <- put(s.app, id, body(), Some(s.ann._2.value))
        g <- get(s.app, id)
        bad <- put(s.app, id, body(text = "other"), Some(s.ann._2.value))
        miss <- get(s.app, newId())
      } yield {
        List(r1, r2, g).foreach { r =>
          assert(r.json.hcursor.downField("feature_context").focus.isEmpty, r.text)
          assert(!r.json.asObject.get.contains("feature_context"))
          noNulls(r)
        }
        assertEquals(bad.status, Status.Conflict)
        noNulls(bad)
        noNulls(miss)
      }
    }
  }

  dbTest("PUT with a different body for the same id is 409 and writes nothing new") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      for {
        _ <- put(s.app, id, body(start = ExonStart, end = ExonEnd), Some(s.ann._2.value))
        c1 <- put(s.app, id, body(start = ExonStart, end = ExonEnd, text = "changed"), Some(s.ann._2.value))
        c2 <- put(s.app, id, body(start = ExonStart, end = ExonEnd + 1), Some(s.ann._2.value))
        c3 <- put(
          s.app,
          id,
          body(start = ExonStart, end = ExonEnd, feature = Some(feature())),
          Some(s.ann._2.value)
        )
        c4 <- put(s.app, id, body(start = ExonStart, end = ExonEnd), Some(s.bob._2.value)) // another author
        n <- counts(xa)
      } yield {
        List(c1, c2, c3, c4).foreach { c =>
          assertEquals(c.status, Status.Conflict, c.text)
          assertEquals(c.code, "conflict")
        }
        assertEquals(n, (1L, 1L, 1L))
      }
    }
  }

  dbTest("PUT 201 for the first and the last base of the sequence; response and GET echo start and end exactly") { xa =>
    stack(xa).flatMap { s =>
      val spans = List((0L, 1L), (4999L, 5000L))
      spans.traverse { case (start, end) =>
        val id = newId()
        for {
          r <- put(s.app, id, body(start = start, end = end), Some(s.ann._2.value))
          g <- get(s.app, id)
        } yield {
          List(r, g).zip(List(Status.Created, Status.Ok)).foreach { case (x, st) =>
            val c = ok(x, st).hcursor
            assertEquals((c.get[Long]("start"), c.get[Long]("end")), (Right(start), Right(end)), x.text)
          }
        }
      } *> counts(xa).map(n => assertEquals(n, (2L, 2L, 2L)))
    }
  }

  dbTest("PUT replay: the alias or the canonical name gives 200 and an identical body; dropping the feature is 409") {
    xa =>
      stack(xa).flatMap { s =>
        val id = newId()
        val first = body(sequence = "chr1", start = ExonStart, end = ExonEnd, feature = Some(feature()))
        for {
          r1 <- put(s.app, id, first, Some(s.ann._2.value))
          canonical <- put(
            s.app,
            id,
            body(sequence = Seq1, start = ExonStart, end = ExonEnd, feature = Some(feature())),
            Some(s.ann._2.value)
          )
          other <- put(
            s.app,
            id,
            body(sequence = "chr1", start = ExonStart, end = ExonEnd),
            Some(s.ann._2.value)
          )
          n <- counts(xa)
        } yield {
          assertEquals(r1.status, Status.Created, r1.text)
          assertEquals(canonical.status, Status.Ok, canonical.text)
          assertEquals(canonical.text, r1.text)
          assertEquals(other.status, Status.Conflict, other.text)
          assertEquals(other.code, "conflict")
          assertEquals(n, (1L, 1L, 1L))
        }
      }
  }

  dbTest("PUT or GET on a hidden or deleted thread is 410 with the same message") { xa =>
    stack(xa).flatMap { s =>
      val hid = newId()
      val del = newId()
      for {
        _ <- put(s.app, hid, body(), Some(s.ann._2.value))
        _ <- put(s.app, del, body(), Some(s.ann._2.value))
        _ <- remove(xa, hid, "hidden")
        _ <- remove(xa, del, "deleted")
        p1 <- put(s.app, hid, body(), Some(s.ann._2.value))
        p2 <- put(s.app, del, body(), Some(s.ann._2.value))
        p3 <- put(s.app, del, body(text = "different"), Some(s.ann._2.value))
        g1 <- get(s.app, hid)
        g2 <- get(s.app, del, Some(s.ann._2.value))
      } yield List(p1, p2, p3, g1, g2).foreach { r =>
        assertEquals(r.status, Status.Gone, r.text)
        assertEquals(r.code, "gone")
        assertEquals(r.message, Removed)
      }
    }
  }

  dbTest("PUT 401 without a cookie and with a garbage cookie; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        a <- put(s.app, newId(), body(), None)
        b <- put(s.app, newId(), body(), Some("garbage"))
        n <- counts(xa)
      } yield {
        List(a, b).foreach { r =>
          assertEquals(r.status, Status.Unauthorized)
          assertEquals(r.code, "unauthenticated")
          assertEquals(r.message, "Not signed in")
        }
        assertEquals(n, (0L, 0L, 0L))
      }
    }
  }

  dbTest("PUT 403 when Origin is missing or not allowed; nothing written") { xa =>
    stack(xa).flatMap { s =>
      for {
        a <- put(s.app, newId(), body(), Some(s.ann._2.value), origin = None)
        b <- put(s.app, newId(), body(), Some(s.ann._2.value), origin = Some("https://evil.example"))
        n <- counts(xa)
      } yield {
        assertEquals(a.status, Status.Forbidden, a.text)
        assertEquals(b.status, Status.Forbidden, b.text)
        assertEquals(n, (0L, 0L, 0L))
      }
    }
  }

  private val invalid: List[(String, Json, String)] = List(
    ("blank body", body(text = "  \n\t "), "body must contain at least one non-whitespace character"),
    ("too long body", body(text = "x" * 10001), "body must have at most 10000 characters"),
    (
      "control character",
      body(text = "a\u0001b"),
      "body must not contain control characters other than tab and line breaks, or unpaired surrogates"
    ),
    ("empty feature id", body(feature = Some(feature(id = ""))), "feature_context.feature_id"),
    ("end past the sequence", body(start = 0, end = 5001), "end 5001 is beyond the sequence length 5000"),
    ("negative start", body(start = -1, end = 10), "start must be >= 0, got -1"),
    ("empty span", body(start = 10, end = 10), "start must be less than end, got start=10 end=10"),
    ("inverted span", body(start = 20, end = 10), "start must be less than end, got start=20 end=10"),
    (
      "end past the sequence, named by its alias",
      body(sequence = "chr2", start = 0, end = 3001),
      "end 3001 is beyond the sequence length 3000"
    ),
    ("unknown assembly", body(assembly = "GCF_999999999.1"), "No assembly with accession GCF_999999999.1"),
    ("unknown sequence", body(sequence = "nope"), "No sequence named nope on this assembly"),
    (
      "unknown annotation set",
      body(feature = Some(feature(set = "no-such-set"))),
      "No annotation set no-such-set on this assembly"
    )
  )

  invalid.foreach { case (name, payload, expected) =>
    dbTest(s"PUT 400 for $name; nothing written") { xa =>
      stack(xa).flatMap { s =>
        for {
          r <- put(s.app, newId(), payload, Some(s.ann._2.value))
          n <- counts(xa)
        } yield {
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assert(r.message.contains(expected), s"message '${r.message}' lacks '$expected'")
          assertEquals(n, (0L, 0L, 0L))
        }
      }
    }
  }

  dbTest("PUT 400 for malformed JSON and wrong types (plain app: not every shape is documented)") { xa =>
    stack(xa).flatMap { s =>
      def raw(p: String) = send(s.plain, Method.PUT, path(newId()), Some(p), Some(Origin), Some(s.ann._2.value))
      for {
        a <- raw("{not json")
        b <- raw(body().mapObject(_.add("start", Json.fromString("one"))).noSpaces)
        c <- raw(body().mapObject(_.remove("body")).noSpaces)
        d <- raw("[]")
        n <- counts(xa)
      } yield {
        List(a, b, c, d).foreach(r => assertEquals(r.status, Status.BadRequest, r.text))
        assertEquals(n, (0L, 0L, 0L))
      }
    }
  }

  dbTest("a malformed thread id is the unknown-route 404 (plain app)") { xa =>
    stack(xa).flatMap { s =>
      for {
        g <- send(s.plain, Method.GET, "/api/v1/threads/not-a-uuid")
        p <- send(
          s.plain,
          Method.PUT,
          "/api/v1/threads/not-a-uuid",
          Some(body().noSpaces),
          Some(Origin),
          Some(s.ann._2.value)
        )
        n <- counts(xa)
      } yield {
        assertEquals(g.status, Status.NotFound)
        assertEquals(p.status, Status.NotFound)
        assertEquals(n, (0L, 0L, 0L))
      }
    }
  }

  dbTest("concurrent identical PUTs: one 201, the rest 200, one set of rows") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      for {
        rs <- List.fill(5)(()).parTraverse(_ => put(s.app, id, body(), Some(s.ann._2.value)))
        n <- counts(xa)
      } yield {
        assertEquals(rs.count(_.status == Status.Created), 1)
        assertEquals(rs.count(_.status == Status.Ok), 4)
        assertEquals(n, (1L, 1L, 1L))
      }
    }
  }

  // GET ---------------------------------------------------------------------------------------------------------

  dbTest("GET: anonymous 200 with mine false; author sees mine true; other user false; garbage cookie is anonymous") {
    xa =>
      stack(xa).flatMap { s =>
        val id = newId()
        for {
          _ <- put(s.app, id, body(), Some(s.ann._2.value))
          anon <- get(s.app, id)
          mine <- get(s.app, id, Some(s.ann._2.value))
          other <- get(s.app, id, Some(s.bob._2.value))
          garbage <- get(s.app, id, Some("garbage"))
        } yield {
          def mineOf(r: AccountsRes) =
            authors(ok(r, Status.Ok)).map(_.hcursor.get[Boolean]("mine").toOption.get)
          assertEquals(mineOf(anon), List(false))
          assertEquals(mineOf(mine), List(true))
          assertEquals(mineOf(other), List(false))
          assertEquals(mineOf(garbage), List(false))
        }
      }
  }

  dbTest("GET 404 for an unknown id") { xa =>
    stack(xa).flatMap { s =>
      get(s.app, newId()).map { r =>
        assertEquals(r.status, Status.NotFound)
        assertEquals(r.code, "not_found")
        assertEquals(r.message, "No thread with that id")
      }
    }
  }

  dbTest("GET 410 for hidden and deleted threads, anonymous and signed in") { xa =>
    stack(xa).flatMap { s =>
      val hid = newId()
      val del = newId()
      for {
        _ <- put(s.app, hid, body(), Some(s.ann._2.value))
        _ <- put(s.app, del, body(), Some(s.ann._2.value))
        _ <- remove(xa, hid, "hidden")
        _ <- remove(xa, del, "deleted")
        rs <- List(hid, del).flatTraverse(i => List(get(s.app, i), get(s.app, i, Some(s.ann._2.value))).sequence)
      } yield rs.foreach { r =>
        assertEquals(r.status, Status.Gone)
        assertEquals(r.message, Removed)
      }
    }
  }

  dbTest("GET: placeholders for non-visible comments before a later visible one; trailing ones are cut") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      for {
        _ <- put(s.app, id, body(), Some(s.ann._2.value))
        c2 <- addComment(xa, id, s.bob._1, "secret", "deleted")
        c3 <- addComment(xa, id, s.bob._1, "visible reply", "visible")
        _ <- addComment(xa, id, s.bob._1, "trailing", "deleted")
        r <- get(s.app, id, Some(s.bob._2.value))
      } yield {
        val j = ok(r, Status.Ok)
        val cs = authors(j)
        assertEquals(cs.size, 3)
        assertEquals(j.hcursor.get[Int]("comment_count"), Right(2))
        val ph = cs(1).hcursor
        assertEquals(ph.get[String]("id"), Right(c2.toString))
        assertEquals(ph.get[String]("status"), Right("deleted"))
        assert(!cs(1).asObject.get.contains("body"), cs(1).noSpaces)
        assert(!r.text.contains("secret"))
        assert(!r.text.contains("trailing"))
        assertEquals(cs(2).hcursor.get[String]("id"), Right(c3.toString))
        assertEquals(cs(2).hcursor.get[Boolean]("mine"), Right(true))
        noNulls(r)
      }
    }
  }

  dbTest("GET: a deleted account's comments show {display_name: 'deleted user', deleted: true}") { xa =>
    stack(xa).flatMap { s =>
      val id = newId()
      for {
        _ <- put(s.app, id, body(), Some(s.ann._2.value))
        _ <- addComment(xa, id, s.bob._1, "bob says", "visible")
        au <- s.a.sessions.authenticate(s.bob._2)
        d <- s.a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
        r <- get(s.app, id)
      } yield {
        assert(d.toString.contains("Deleted"), d.toString)
        val cs = authors(ok(r, Status.Ok))
        assertEquals(cs.size, 2)
        val a = cs(1).hcursor.downField("author")
        assertEquals(a.get[String]("display_name"), Right("deleted user"))
        assertEquals(a.get[Boolean]("deleted"), Right(true))
        assertEquals(cs(0).hcursor.downField("author").get[String]("display_name"), Right("Ann"))
        assertEquals(cs(1).hcursor.get[String]("body"), Right("bob says"))
        noNulls(r)
      }
    }
  }

  dbTest("the jbrowse-config route still answers with its own printer after the comments routes are mounted") { xa =>
    stack(xa).flatMap { s =>
      send(s.app, Method.GET, s"/api/v1/assemblies/$Asm/jbrowse-config", None, None, None).map { r =>
        assertEquals(r.status, Status.Ok, r.text)
      }
    }
  }
}
