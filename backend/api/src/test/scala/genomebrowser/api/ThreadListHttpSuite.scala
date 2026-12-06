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

private[api] final case class ThreadListStack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    cookie: String
)

/** GET /assemblies/{asm}/threads; every documented exchange is validated against openapi.yaml. */
class ThreadListHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Asm = "GCF_000000001.1"
  private val Seq1 = "NC_000001.1"

  private def stack(xa: Transactor[IO]): IO[ThreadListStack] =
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
      session = res match {
        case SignUpResult.SignedUp(_, s) => s.value
        case other                       => fail(s"$other")
      }
    } yield ThreadListStack(a, ContractValidator.validating(a.app), a.app, session)

  private def get(app: HttpApp[IO], p: String, cookie: Option[String] = None): IO[AccountsRes] = {
    val base = Request[IO](Method.GET, Uri.unsafeFromString(p))
    val req = cookie.fold(base)(c => base.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(req).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def threads(asm: String = Asm, cursor: Option[String] = None) =
    s"/api/v1/assemblies/$asm/threads" + cursor.fold("")(c => s"?cursor=$c")

  private def create(
      s: ThreadListStack,
      start: Long,
      end: Long,
      text: String = "Is this exon real?",
      feature: Boolean = false
  ) = {
    val fields = List(
      "assembly" -> Json.fromString(Asm),
      "sequence" -> Json.fromString("chr1"),
      "start" -> Json.fromLong(start),
      "end" -> Json.fromLong(end),
      "body" -> Json.fromString(text)
    ) ++ Option.when(feature)(
      "feature_context" -> Json.obj(
        "annotation_set_id" -> Json.fromString("ncbi-refseq-test1"),
        "feature_id" -> Json.fromString("exon-XM_1-3"),
        "feature_type" -> Json.fromString("exon"),
        "label" -> Json.fromString("exon 3 of XM_1")
      )
    )
    val req = Request[IO](Method.PUT, Uri.unsafeFromString(s"/api/v1/threads/${UUID.randomUUID()}"))
      .withEntity(Json.fromFields(fields).noSpaces)
      .withContentType(`Content-Type`(MediaType.application.json))
      .putHeaders(Header.Raw(ci"Origin", TestApp.Origin), Header.Raw(ci"Cookie", s"gb_session=${s.cookie}"))
    s.app.run(req).flatMap(r => r.bodyText.compile.string.map(t => assertEquals(r.status, Status.Created, t)))
  }

  private def bulk(xa: Transactor[IO], n: Int): IO[Unit] =
    (for {
      u <- sql"SELECT id FROM app_user LIMIT 1".query[Long].unique
      sid <- sql"SELECT id FROM sequence WHERE name = $Seq1".query[Long].unique
      aid <- sql"SELECT id FROM assembly WHERE accession = $Asm".query[Long].unique
      _ <- doobie.Fragment
        .const(s"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview, preview_author_id)
              SELECT ('50000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $u, '$t0', '$t0'::timestamptz + g * interval '1 second', 'visible', 1, 'p', $u
              FROM generate_series(1, $n) g""")
        .update
        .run
      _ <- doobie.Fragment
        .const(s"""INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible)
              SELECT ('50000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $aid, $sid,
                     int8range(g * 9, g * 9 + 3), 'original', '$t0', true, true
              FROM generate_series(1, $n) g""")
        .update
        .run
    } yield ()).transact(xa)

  private def noNulls(r: AccountsRes): Unit = assert(!r.text.contains("null"), s"null in ${r.text}")

  private def arr(j: Json, k: String): Vector[Json] = j.hcursor.downField(k).focus.flatMap(_.asArray).get
  private def idsOf(r: AccountsRes): Vector[String] =
    arr(r.json, "threads").map(_.hcursor.get[String]("id").toOption.get)
  private def next(r: AccountsRes): Option[String] = r.json.hcursor.get[String]("next_cursor").toOption

  private def b64(s: String) = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes("UTF-8"))

  dbTest("200 page shapes: full thread summary, no next_cursor on a short page, no null") { xa =>
    stack(xa).flatMap { s =>
      for {
        empty <- get(s.app, threads())
        _ <- create(s, 100, 200, text = "  Is this\n exon real?  ", feature = true)
        _ <- create(s, 300, 400)
        r <- get(s.app, threads())
      } yield {
        assertEquals(empty.status, Status.Ok, empty.text)
        assertEquals(empty.json.noSpaces, """{"threads":[]}""")
        assertEquals(r.status, Status.Ok, r.text)
        noNulls(r)
        assertEquals(r.json.asObject.get.keys.toSet, Set("threads"))
        // frozen clock: equal activity times, so the order is by id; find the threads by span instead
        val ts = arr(r.json, "threads").sortBy(_.hcursor.get[Long]("start").toOption.get).reverse
        assertEquals(ts.size, 2)
        val first = ts(0).hcursor
        assertEquals((first.get[Long]("start"), first.get[Long]("end")), (Right(300L), Right(400L)))
        assert(ts(0).asObject.get("feature_label").isEmpty)
        val second = ts(1).hcursor
        assertEquals(second.get[String]("sequence"), Right(Seq1))
        assertEquals(second.get[String]("preview"), Right("Is this exon real?"))
        assertEquals(second.get[String]("feature_label"), Right("exon 3 of XM_1"))
        assertEquals(second.get[Int]("comment_count"), Right(1))
        assertEquals(second.downField("author").get[String]("display_name"), Right("Ann"))
      }
    }
  }

  dbTest("120 threads: next_cursor present on full pages, omitted on the last; following it walks all pages") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- bulk(xa, 120)
        p1 <- get(s.app, threads())
        p2 <- get(s.app, threads(cursor = next(p1)))
        p3 <- get(s.app, threads(cursor = next(p2)))
      } yield {
        List(p1, p2, p3).foreach { r =>
          assertEquals(r.status, Status.Ok, r.text)
          noNulls(r)
        }
        assertEquals(List(p1, p2, p3).map(idsOf(_).size), List(50, 50, 20))
        assert(next(p1).isDefined && next(p2).isDefined)
        assertEquals(next(p3), None)
        assert(!p3.text.contains("next_cursor"))
        val all = List(p1, p2, p3).flatMap(idsOf(_))
        assertEquals(all, (1 to 120).reverse.map(g => "50000000-0000-0000-0000-" + "%012d".format(g)).toList)
      }
    }
  }

  dbTest("exactly 50 threads: no next_cursor") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- bulk(xa, 50)
        r <- get(s.app, threads())
      } yield {
        assertEquals(idsOf(r).size, 50)
        assertEquals(next(r), None)
      }
    }
  }

  dbTest("400 Invalid cursor: garbage, empty, non-canonical, wrong shape, 128 characters") { xa =>
    stack(xa).flatMap { s =>
      val bad = List(
        "!!!notbase64",
        "",
        b64(s"1:${UUID.randomUUID().toString.toUpperCase}"),
        b64(s"1:${UUID.randomUUID()}x"),
        b64(s"+1:${UUID.randomUUID()}"),
        b64("hello"),
        b64(s"12345678901234567890:${UUID.randomUUID()}"),
        "A" * 128,
        b64("x" * 90).take(120).padTo(128, 'B')
      )
      bad.traverse(c => get(s.app, threads(cursor = Some(c)))).map { rs =>
        rs.zip(bad).foreach { case (r, c) =>
          assertEquals(r.status, Status.BadRequest, s"cursor '$c': ${r.text}")
          assertEquals(r.code, "invalid_request")
          assertEquals(r.message, "Invalid cursor")
        }
      }
    }
  }

  dbTest("400 comes before the assembly lookup: unknown assembly and bad accession with a bad cursor") { xa =>
    stack(xa).flatMap { s =>
      for {
        unknown <- get(s.app, threads(asm = "GCF_999999999.1", cursor = Some("garbage!")))
        fmt <- get(s.app, threads(asm = "not-an-accession", cursor = Some("garbage!")))
      } yield List(unknown, fmt).foreach { r =>
        assertEquals(r.status, Status.BadRequest, r.text)
        assertEquals(r.message, "Invalid cursor")
      }
    }
  }

  dbTest("a well-formed cursor on an unknown assembly is 404") { xa =>
    stack(xa).flatMap { s =>
      val c = b64(s"1000000:${UUID.randomUUID()}")
      get(s.app, threads(asm = "GCF_999999999.1", cursor = Some(c))).map { r =>
        assertEquals(r.status, Status.NotFound, r.text)
      }
    }
  }

  dbTest("a cursor past the end gives an empty page") { xa =>
    stack(xa).flatMap { s =>
      val c = b64(s"1000000:${UUID.randomUUID()}")
      for {
        _ <- create(s, 100, 200)
        r <- get(s.app, threads(cursor = Some(c)))
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(r.json.noSpaces, """{"threads":[]}""")
      }
    }
  }

  dbTest("404: bad accession format and unknown assembly; messages match markers and the catalog endpoints") { xa =>
    stack(xa).flatMap { s =>
      for {
        fmt <- get(s.app, threads(asm = "not-an-accession"))
        unknownAsm <- get(s.app, threads(asm = "GCF_999999999.1"))
        mFmt <- get(s.app, s"/api/v1/assemblies/not-an-accession/markers?seq=$Seq1&start=0&end=10")
        mUnknown <- get(s.app, s"/api/v1/assemblies/GCF_999999999.1/markers?seq=$Seq1&start=0&end=10")
      } yield {
        List(fmt, unknownAsm).foreach { r =>
          assertEquals(r.status, Status.NotFound, r.text)
          assertEquals(r.code, "not_found")
        }
        assertEquals(fmt.message, "No assembly with that accession")
        assertEquals(unknownAsm.message, "No assembly with accession GCF_999999999.1")
        assertEquals(fmt.message, mFmt.message)
        assertEquals(unknownAsm.message, mUnknown.message)
      }
    }
  }

  dbTest("anonymous, garbage cookie and valid cookie all get 200") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- create(s, 100, 200)
        anon <- get(s.app, threads())
        garbage <- get(s.app, threads(), Some("garbage"))
        valid <- get(s.app, threads(), Some(s.cookie))
      } yield {
        List(anon, garbage, valid).foreach(r => assertEquals(r.status, Status.Ok, r.text))
        assertEquals(garbage.text, anon.text)
        assertEquals(valid.text, anon.text)
        assertEquals(idsOf(anon).size, 1)
      }
    }
  }
}
