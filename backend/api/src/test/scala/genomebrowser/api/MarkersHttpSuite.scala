package genomebrowser.api

import cats.effect.IO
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

private[api] final case class MarkersStack(
    a: TestApp.Accounts,
    app: HttpApp[IO],
    plain: HttpApp[IO],
    cookie: String
)

/** GET /assemblies/{asm}/markers; every documented exchange is validated against openapi.yaml. */
class MarkersHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Asm = "GCF_000000001.1"
  private val Seq1 = "NC_000001.1"

  private def stack(xa: Transactor[IO]): IO[MarkersStack] =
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
    } yield MarkersStack(a, ContractValidator.validating(a.app), a.app, session)

  private def get(app: HttpApp[IO], p: String, cookie: Option[String] = None): IO[AccountsRes] = {
    val base = Request[IO](Method.GET, Uri.unsafeFromString(p))
    val req = cookie.fold(base)(c => base.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(req).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def markers(asm: String = Asm, seq: String = Seq1, start: String = "0", end: String = "5000") =
    s"/api/v1/assemblies/$asm/markers?seq=$seq&start=$start&end=$end"

  private def create(
      s: MarkersStack,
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
              SELECT ('50000000-0000-0000-0000-' || lpad(g::text, 12, '0'))::uuid, $u, '$t0', '$t0', 'visible', 1, 'p', $u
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

  dbTest("200 threads: full shape, bins [], no null, no feature_label when absent") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- create(s, 100, 200, text = "  Is this\n exon real?  ", feature = true)
        _ <- create(s, 300, 400)
        r <- get(s.app, markers(seq = "chr1"))
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        noNulls(r)
        val j = r.json
        assertEquals(arr(j, "bins"), Vector.empty[Json])
        val ts = arr(j, "threads")
        assertEquals(ts.size, 2)
        val a = ts(0).hcursor
        assertEquals((a.get[Long]("start"), a.get[Long]("end")), (Right(100L), Right(200L)))
        assertEquals(a.get[String]("sequence"), Right(Seq1))
        assertEquals(a.get[String]("preview"), Right("Is this exon real?"))
        assertEquals(a.get[Int]("comment_count"), Right(1))
        assertEquals(a.get[String]("feature_label"), Right("exon 3 of XM_1"))
        assertEquals(a.downField("author").get[String]("display_name"), Right("Ann"))
        assertEquals(a.downField("author").get[Boolean]("deleted"), Right(false))
        assert(ts(1).asObject.get("feature_label").isEmpty)
      }
    }
  }

  dbTest("200 empty: no threads and no bins; past-end and negative start clamp") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- create(s, 4900, 5000)
        none <- get(s.app, markers(start = "10", end = "20"))
        past <- get(s.app, markers(start = "4000", end = "5435"))
        neg <- get(s.app, markers(start = "-5", end = "4950"))
        beyond <- get(s.app, markers(start = "6000", end = "7000"))
        same <- get(s.app, markers(start = "4950", end = "4950"))
      } yield {
        assertEquals(arr(none.json, "threads").size, 0)
        assertEquals(arr(none.json, "bins").size, 0)
        assertEquals(arr(past.json, "threads").size, 1)
        assertEquals(arr(neg.json, "threads").size, 1)
        List(none, past, neg, beyond, same).foreach { r =>
          assertEquals(r.status, Status.Ok, r.text)
          noNulls(r)
        }
        assertEquals(arr(beyond.json, "threads").size, 0)
        assertEquals(arr(same.json, "threads").size, 0)
      }
    }
  }

  dbTest(
    "half-open overlap: a region that only touches a thread's end or start excludes it; one base of overlap includes it"
  ) { xa =>
    stack(xa).flatMap { s =>
      def starts(r: AccountsRes): List[Long] =
        arr(r.json, "threads").toList.map(_.hcursor.get[Long]("start").toOption.get)
      def at(start: Long, end: Long) = get(s.app, markers(start = start.toString, end = end.toString))
      for {
        _ <- create(s, 10, 20)
        _ <- create(s, 4999, 5000)
        after <- at(20, 30)
        before <- at(0, 10)
        lastBase <- at(19, 20)
        firstBase <- at(0, 11)
        tail <- at(4999, 5000)
        justBefore <- at(4990, 4999)
        wholeSequence <- at(0, 5000)
      } yield {
        List(after, before, lastBase, firstBase, tail, justBefore, wholeSequence).foreach { r =>
          assertEquals(r.status, Status.Ok, r.text)
          noNulls(r)
        }
        assertEquals(starts(after), Nil)
        assertEquals(starts(before), Nil)
        assertEquals(starts(lastBase), List(10L))
        assertEquals(starts(firstBase), List(10L))
        assertEquals(starts(tail), List(4999L))
        assertEquals(starts(justBefore), Nil)
        assertEquals(starts(wholeSequence), List(10L, 4999L))
      }
    }
  }

  dbTest("200 bins: threads [], bins with count and positive width") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- bulk(xa, 501)
        r <- get(s.app, markers())
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        noNulls(r)
        assertEquals(arr(r.json, "threads"), Vector.empty[Json])
        val bs = arr(r.json, "bins")
        assert(bs.nonEmpty && bs.size <= 100)
        assertEquals(bs.map(_.hcursor.get[Int]("count").toOption.get).sum, 501)
        val first = bs.head.hcursor
        assertEquals(first.get[Long]("start"), Right(0L))
        assertEquals(first.get[Long]("end"), Right(50L))
      }
    }
  }

  dbTest("exactly 500 threads are returned as threads") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- bulk(xa, 500)
        r <- get(s.app, markers())
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(arr(r.json, "threads").size, 500)
        assertEquals(arr(r.json, "bins").size, 0)
      }
    }
  }

  dbTest("400 when start > end, with the fixed message; start = end is 200") { xa =>
    stack(xa).flatMap { s =>
      for {
        bad <- get(s.app, markers(start = "20", end = "10"))
        badUnknown <- get(s.app, markers(asm = "GCF_999999999.1", start = "20", end = "10"))
      } yield {
        List(bad, badUnknown).foreach { r =>
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assertEquals(r.message, "start must not be greater than end")
        }
      }
    }
  }

  dbTest("404: bad accession format, unknown assembly, unknown sequence; messages match the catalog endpoints") { xa =>
    stack(xa).flatMap { s =>
      for {
        fmt <- get(s.app, markers(asm = "not-an-accession"))
        unknownAsm <- get(s.app, markers(asm = "GCF_999999999.1"))
        unknownSeq <- get(s.app, markers(seq = "nope"))
        catFmt <- get(s.app, "/api/v1/assemblies/not-an-accession/jbrowse-config")
        catUnknown <- get(s.app, "/api/v1/assemblies/GCF_999999999.1/jbrowse-config")
      } yield {
        List(fmt, unknownAsm, unknownSeq).foreach { r =>
          assertEquals(r.status, Status.NotFound, r.text)
          assertEquals(r.code, "not_found")
        }
        assertEquals(fmt.message, "No assembly with that accession")
        assertEquals(unknownAsm.message, "No assembly with accession GCF_999999999.1")
        assertEquals(unknownSeq.message, "No sequence named nope on this assembly")
        // consistent with the catalog endpoint
        assertEquals(catFmt.message, fmt.message)
        assertEquals(catUnknown.message, unknownAsm.message)
      }
    }
  }

  dbTest("anonymous, garbage cookie and valid cookie all get 200") { xa =>
    stack(xa).flatMap { s =>
      for {
        _ <- create(s, 100, 200)
        anon <- get(s.app, markers())
        garbage <- get(s.app, markers(), Some("garbage"))
        valid <- get(s.app, markers(), Some(s.cookie))
      } yield {
        List(anon, garbage, valid).foreach(r => assertEquals(r.status, Status.Ok, r.text))
        assertEquals(garbage.text, anon.text)
        assertEquals(valid.text, anon.text)
      }
    }
  }

  dbTest(
    "plain app: non-integer or missing start/end/seq gets the undocumented unknown-route 404 (generated router does not match)"
  ) { xa =>
    stack(xa).flatMap { s =>
      for {
        abc <- get(s.plain, markers(start = "abc"))
        dec <- get(s.plain, markers(end = "1.5"))
        noEnd <- get(s.plain, s"/api/v1/assemblies/$Asm/markers?seq=$Seq1&start=0")
        noSeq <- get(s.plain, s"/api/v1/assemblies/$Asm/markers?start=0&end=10")
      } yield List(abc, dec, noEnd, noSeq).foreach(r => assertEquals(r.status, Status.NotFound, r.text))
    }
  }
}
