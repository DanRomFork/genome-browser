package genomebrowser.api

import cats.effect.IO
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.db.annotation.{AnnotationIndexes, IndexLookup}
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.{Accession, AnnotationSetId}
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

private[api] final case class FeatureStack(app: HttpApp[IO], plain: HttpApp[IO], cookie: String)

/** B6.4: PUT /threads/{id} with a server-verified feature context. Documented exchanges go through ContractValidator.
  */
class FeatureContextHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Asm = "GCF_000000001.1"
  private val Chr1 = "NC_000001.1"
  private val Chr2 = "NC_000002.1"
  private val Set1 = "ncbi-refseq-test1"

  private def stack(xa: Transactor[IO], annotations: AnnotationIndexes[IO] = TestApp.tinyIndexes): IO[FeatureStack] =
    for {
      a <- TestApp.withComments(xa, t0, annotations = annotations)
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
    } yield FeatureStack(ContractValidator.validating(a.app), a.app, cookie)

  private def claim(id: String, part: String, set: String = Set1): Json =
    Json.obj(
      "annotation_set_id" -> Json.fromString(set),
      "feature_id" -> Json.fromString(id),
      "part" -> Json.fromString(part)
    )

  private def body(start: Long, end: Long, feature: Option[Json], sequence: String = Chr1): Json =
    Json.fromFields(
      List(
        "assembly" -> Json.fromString(Asm),
        "sequence" -> Json.fromString(sequence),
        "start" -> Json.fromLong(start),
        "end" -> Json.fromLong(end),
        "body" -> Json.fromString("Is this real?")
      ) ++ feature.map("feature_context" -> _)
    )

  private def call(app: HttpApp[IO], method: Method, p: String, payload: Option[String], cookie: Option[String]) = {
    val base = Request[IO](method, Uri.unsafeFromString(p))
    val withBody =
      payload.fold(base)(b => base.withEntity(b).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = if (method == Method.PUT) withBody.putHeaders(Header.Raw(ci"Origin", TestApp.Origin)) else withBody
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app.run(withCookie).flatMap(r => r.bodyText.compile.string.map(t => AccountsRes(r.status, r.headers, t, r)))
  }

  private def put(app: HttpApp[IO], s: FeatureStack, id: UUID, payload: Json) =
    call(app, Method.PUT, s"/api/v1/threads/$id", Some(payload.noSpaces), Some(s.cookie))

  private def get(s: FeatureStack, p: String) = call(s.app, Method.GET, p, None, Some(s.cookie))

  private def threadCount(xa: Transactor[IO]): IO[Long] =
    sql"SELECT count(*) FROM thread".query[Long].unique.transact(xa)

  private def context(r: AccountsRes): Json =
    r.json.hcursor.downField("feature_context").focus.getOrElse(fail(s"no feature_context in ${r.text}"))

  // ---- 201 with the computed label -------------------------------------------------------------------------------

  private val golden: List[(String, String, String, String, Long, Long, String)] = List(
    ("gene, + strand", "gene-LOC900001", "gene", Chr1, 200, 1400, "gene orxA"),
    ("gene, - strand", "gene-LOC900002", "gene", Chr1, 1100, 2300, "gene orxB"),
    ("transcript, + strand", "rna-XM_900001.1", "transcript", Chr1, 200, 1400, "transcript XM_900001.1 (gene orxA)"),
    ("transcript, - strand", "rna-XM_900003.1", "transcript", Chr1, 1100, 2300, "transcript XM_900003.1 (gene orxB)"),
    ("exon 1, + strand", "rna-XM_900001.1", "exon", Chr1, 200, 400, "exon 1 of transcript XM_900001.1 (gene orxA)"),
    ("exon 3, + strand", "rna-XM_900001.1", "exon", Chr1, 1000, 1400, "exon 3 of transcript XM_900001.1 (gene orxA)"),
    (
      "exon 1, - strand (rightmost)",
      "rna-XM_900003.1",
      "exon",
      Chr1,
      2100,
      2300,
      "exon 1 of transcript XM_900003.1 (gene orxB)"
    ),
    (
      "exon 3, - strand (leftmost)",
      "rna-XM_900003.1",
      "exon",
      Chr1,
      1100,
      1300,
      "exon 3 of transcript XM_900003.1 (gene orxB)"
    ),
    (
      "intron 1, + strand",
      "rna-XM_900001.1",
      "intron",
      Chr1,
      400,
      600,
      "intron 1 of transcript XM_900001.1 (gene orxA)"
    ),
    (
      "intron 2, + strand",
      "rna-XM_900001.1",
      "intron",
      Chr1,
      800,
      1000,
      "intron 2 of transcript XM_900001.1 (gene orxA)"
    ),
    (
      "intron 1, - strand",
      "rna-XM_900003.1",
      "intron",
      Chr1,
      1800,
      2100,
      "intron 1 of transcript XM_900003.1 (gene orxB)"
    ),
    (
      "intron 2, - strand",
      "rna-XM_900003.1",
      "intron",
      Chr1,
      1300,
      1600,
      "intron 2 of transcript XM_900003.1 (gene orxB)"
    ),
    (
      "single-exon transcript, exon 1",
      "rna-XM_900004.1",
      "exon",
      Chr1,
      3000,
      3600,
      "exon 1 of transcript XM_900004.1 (gene orxC)"
    ),
    ("last base of chr2", "rna-XM_900005.1", "exon", Chr2, 2800, 3000, "exon 2 of transcript XM_900005.1 (gene orxD)")
  )

  golden.foreach { case (name, id, part, seq, start, end, label) =>
    dbTest(s"PUT 201 with the server label, and GET, markers and the thread list echo part and label: $name") { xa =>
      stack(xa).flatMap { s =>
        val tid = UUID.randomUUID()
        val markersPath = s"/api/v1/assemblies/$Asm/markers?seq=$seq&start=0&end=5000"
        for {
          r <- put(s.app, s, tid, body(start, end, Some(claim(id, part)), seq))
          g <- get(s, s"/api/v1/threads/$tid")
          m <- get(s, markersPath)
          l <- get(s, s"/api/v1/assemblies/$Asm/threads")
        } yield {
          assertEquals(r.status, Status.Created, r.text)
          val c = context(r).hcursor
          assertEquals(c.get[String]("part"), Right(part))
          assertEquals(c.get[String]("label"), Right(label))
          assertEquals(c.get[String]("feature_id"), Right(id))
          assertEquals(c.get[String]("annotation_set_id"), Right(Set1))
          assertEquals(context(g), context(r))
          assertEquals(
            m.json.hcursor.downField("threads").downArray.get[String]("feature_label"),
            Right(label)
          )
          assertEquals(
            l.json.hcursor.downField("threads").downArray.get[String]("feature_label"),
            Right(label)
          )
          assert(!r.text.contains("null"), r.text)
        }
      }
    }
  }

  dbTest("the alias sequence name works with a feature context") { xa =>
    stack(xa).flatMap { s =>
      put(s.app, s, UUID.randomUUID(), body(600, 800, Some(claim("rna-XM_900001.1", "exon")), "chr1")).map { r =>
        assertEquals(r.status, Status.Created, r.text)
        assertEquals(context(r).hcursor.get[String]("label"), Right("exon 2 of transcript XM_900001.1 (gene orxA)"))
      }
    }
  }

  // ---- the client cannot set the label ---------------------------------------------------------------------------

  dbTest("an extra label in feature_context is ignored: 201 and the computed label (plain app, closed schema broken)") {
    xa =>
      stack(xa).flatMap { s =>
        val tid = UUID.randomUUID()
        val forged = claim("rna-XM_900001.1", "exon").mapObject(_.add("label", Json.fromString("forged")))
        for {
          r <- put(s.plain, s, tid, body(600, 800, Some(forged)))
          g <- get(s, s"/api/v1/threads/$tid")
        } yield {
          assertEquals(r.status, Status.Created, r.text)
          assertEquals(context(r).hcursor.get[String]("label"), Right("exon 2 of transcript XM_900001.1 (gene orxA)"))
          assertEquals(context(g).hcursor.get[String]("label"), Right("exon 2 of transcript XM_900001.1 (gene orxA)"))
          assert(!r.text.contains("forged"), r.text)
        }
      }
  }

  dbTest("the removed request fields: only feature_type and label, no part, is 400 (plain app)") { xa =>
    stack(xa).flatMap { s =>
      val old = Json.obj(
        "annotation_set_id" -> Json.fromString(Set1),
        "feature_id" -> Json.fromString("rna-XM_900001.1"),
        "feature_type" -> Json.fromString("exon"),
        "label" -> Json.fromString("exon 2")
      )
      for {
        r <- put(s.plain, s, UUID.randomUUID(), body(600, 800, Some(old)))
        n <- threadCount(xa)
      } yield {
        assertEquals(r.status, Status.BadRequest, r.text)
        assertEquals(r.code, "invalid_request")
        assertEquals(n, 0L)
      }
    }
  }

  // ---- 400 -------------------------------------------------------------------------------------------------------

  private val bad: List[(String, Json, String)] = List(
    (
      "feature not found",
      body(200, 1400, Some(claim("rna-XM_1.1", "transcript"))),
      "No feature rna-XM_1.1 in annotation set ncbi-refseq-test1"
    ),
    (
      "an exon feature id",
      body(200, 400, Some(claim("exon-XM_900001.1-1", "exon"))),
      "No feature exon-XM_900001.1-1 in annotation set ncbi-refseq-test1"
    ),
    (
      "span off by one at the end",
      body(600, 801, Some(claim("rna-XM_900001.1", "exon"))),
      "No exon of rna-XM_900001.1 has start=600 end=801"
    ),
    (
      "span off by one at the start",
      body(601, 800, Some(claim("rna-XM_900001.1", "exon"))),
      "No exon of rna-XM_900001.1 has start=601 end=800"
    ),
    (
      "gene span off by one",
      body(1100, 2299, Some(claim("gene-LOC900002", "gene"))),
      "Gene gene-LOC900002 spans start=1100 end=2300, not start=1100 end=2299"
    ),
    (
      "feature on another sequence",
      body(2000, 3000, Some(claim("rna-XM_900005.1", "exon"))),
      "Feature rna-XM_900005.1 is on NC_000002.1, not NC_000001.1"
    ),
    (
      "intron of a single-exon transcript",
      body(3000, 3600, Some(claim("rna-XM_900004.1", "intron"))),
      "rna-XM_900004.1 has no intron with start=3000 end=3600"
    ),
    (
      "gene id with part transcript",
      body(200, 1400, Some(claim("gene-LOC900001", "transcript"))),
      "Feature gene-LOC900001 has no exons, so it is not a transcript"
    ),
    (
      "transcript id with part gene",
      body(200, 1400, Some(claim("rna-XM_900001.1", "gene"))),
      "Feature rna-XM_900001.1 is not a top-level feature, so it is not a gene"
    ),
    (
      "wrong set (a set not on this assembly)",
      body(200, 1400, Some(claim("gene-LOC900001", "gene", set = "other-set"))),
      "No annotation set other-set on this assembly"
    ),
    (
      "feature_id shape",
      body(200, 1400, Some(claim("has space", "gene"))),
      "feature_context.feature_id"
    )
  )

  bad.foreach { case (name, payload, expected) =>
    dbTest(s"PUT 400 invalid_request: $name; nothing written") { xa =>
      stack(xa).flatMap { s =>
        for {
          r <- put(s.app, s, UUID.randomUUID(), payload)
          n <- threadCount(xa)
        } yield {
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assert(r.message.contains(expected), s"message '${r.message}' lacks '$expected'")
          assertEquals(n, 0L)
        }
      }
    }
  }

  for (part <- List("cds", "Exon", "", "mRNA"))
    dbTest(s"PUT 400 invalid_request for part '$part' (plain app: the closed enum is a decode failure)") { xa =>
      stack(xa).flatMap { s =>
        for {
          r <- put(s.plain, s, UUID.randomUUID(), body(600, 800, Some(claim("rna-XM_900001.1", part))))
          n <- threadCount(xa)
        } yield {
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
          assertEquals(n, 0L)
        }
      }
    }

  dbTest("PUT 400 for a missing part, and for a null part (plain app)") { xa =>
    stack(xa).flatMap { s =>
      val noPart = claim("rna-XM_900001.1", "exon").mapObject(_.remove("part"))
      val nullPart = claim("rna-XM_900001.1", "exon").mapObject(_.add("part", Json.Null))
      for {
        a <- put(s.plain, s, UUID.randomUUID(), body(600, 800, Some(noPart)))
        b <- put(s.plain, s, UUID.randomUUID(), body(600, 800, Some(nullPart)))
        n <- threadCount(xa)
      } yield {
        List(a, b).foreach { r =>
          assertEquals(r.status, Status.BadRequest, r.text)
          assertEquals(r.code, "invalid_request")
        }
        assertEquals(n, 0L)
      }
    }
  }

  // ---- 503 -------------------------------------------------------------------------------------------------------

  dbTest("503 unavailable only when a feature context is sent and the index is unavailable; reads are unaffected") {
    xa =>
      stack(xa, TestApp.noIndexes).flatMap { s =>
        val plainId = UUID.randomUUID()
        for {
          down <- put(s.app, s, UUID.randomUUID(), body(600, 800, Some(claim("rna-XM_900001.1", "exon"))))
          afterDown <- threadCount(xa)
          ok <- put(s.app, s, plainId, body(600, 800, None))
          g <- get(s, s"/api/v1/threads/$plainId")
          m <- get(s, s"/api/v1/assemblies/$Asm/markers?seq=$Chr1&start=0&end=5000")
          l <- get(s, s"/api/v1/assemblies/$Asm/threads")
          catalog <- get(s, "/api/v1/assemblies")
        } yield {
          assertEquals(down.status, Status.ServiceUnavailable, down.text)
          assertEquals(down.code, "unavailable")
          assert(down.message.contains(Set1), down.message)
          assertEquals(afterDown, 0L)
          assertEquals(ok.status, Status.Created, ok.text)
          List(g, m, l, catalog).foreach(r => assertEquals(r.status, Status.Ok, r.text))
        }
      }
  }

  dbTest("an invalid claim on an unregistered set is 400, not 503, when the index is unavailable") { xa =>
    stack(xa, TestApp.noIndexes).flatMap { s =>
      put(s.app, s, UUID.randomUUID(), body(600, 800, Some(claim("x", "exon", set = "nope")))).map { r =>
        assertEquals(r.status, Status.BadRequest, r.text)
        assert(r.message.contains("No annotation set nope on this assembly"), r.message)
      }
    }
  }

  // ---- replay, conflict, precedence ------------------------------------------------------------------------------

  dbTest("replay of the same claim is 200 with an identical body; another part, id, or none is 409") { xa =>
    stack(xa).flatMap { s =>
      val id = UUID.randomUUID()
      def wide(f: Option[Json]) = body(200, 1400, f)
      for {
        r1 <- put(s.app, s, id, wide(Some(claim("gene-LOC900001", "gene"))))
        r2 <- put(s.app, s, id, wide(Some(claim("gene-LOC900001", "gene"))))
        asTranscript <- put(s.app, s, id, wide(Some(claim("rna-XM_900001.1", "transcript"))))
        otherTranscript <- put(s.app, s, id, wide(Some(claim("rna-XM_900002.1", "transcript"))))
        none <- put(s.app, s, id, wide(None))
        n <- threadCount(xa)
      } yield {
        assertEquals(r1.status, Status.Created, r1.text)
        assertEquals(r2.status, Status.Ok, r2.text)
        assertEquals(r2.text, r1.text)
        List(asTranscript, otherTranscript, none).foreach { r =>
          assertEquals(r.status, Status.Conflict, r.text)
          assertEquals(r.code, "conflict")
        }
        assertEquals(n, 1L)
      }
    }
  }

  dbTest("a thread without a feature, repeated with a valid claim on the same span, is 409") { xa =>
    stack(xa).flatMap { s =>
      val id = UUID.randomUUID()
      for {
        _ <- put(s.app, s, id, body(600, 800, None))
        r <- put(s.app, s, id, body(600, 800, Some(claim("rna-XM_900001.1", "exon"))))
      } yield assertEquals(r.status, Status.Conflict, r.text)
    }
  }

  dbTest("a replay ignores the stored label wording: 200 after the label was rewritten in the database") { xa =>
    stack(xa).flatMap { s =>
      val id = UUID.randomUUID()
      val req = body(600, 800, Some(claim("rna-XM_900001.1", "exon")))
      for {
        _ <- put(s.app, s, id, req)
        _ <- sql"UPDATE thread SET feature_label = 'older wording' WHERE id = $id".update.run.transact(xa)
        r <- put(s.app, s, id, req)
      } yield {
        assertEquals(r.status, Status.Ok, r.text)
        assertEquals(context(r).hcursor.get[String]("label"), Right("older wording"))
      }
    }
  }

  dbTest("an invalid claim on a taken id is 400, not 409; a valid claim on a removed thread is 410") { xa =>
    stack(xa).flatMap { s =>
      val id = UUID.randomUUID()
      val good = body(600, 800, Some(claim("rna-XM_900001.1", "exon")))
      for {
        _ <- put(s.app, s, id, good)
        invalid <- put(s.app, s, id, body(600, 801, Some(claim("rna-XM_900001.1", "exon"))))
        _ <- sql"UPDATE comment SET status = 'hidden', hidden_at = $t0 WHERE thread_id = $id".update.run.transact(xa)
        _ <-
          sql"UPDATE thread SET status = 'hidden', comment_count = 0, preview = NULL, preview_author_id = NULL WHERE id = $id".update.run
            .transact(xa)
        gone <- put(s.app, s, id, good)
        invalidGone <- put(s.app, s, id, body(600, 801, Some(claim("rna-XM_900001.1", "exon"))))
      } yield {
        assertEquals(invalid.status, Status.BadRequest, invalid.text)
        assertEquals(gone.status, Status.Gone, gone.text)
        assertEquals(invalidGone.status, Status.BadRequest, invalidGone.text)
      }
    }
  }

  dbTest("an unavailable index is 503 even for a replay") { xa =>
    for {
      up <- stack(xa)
      id = UUID.randomUUID()
      req = body(600, 800, Some(claim("rna-XM_900001.1", "exon")))
      first <- put(up.app, up, id, req)
      down <- TestApp
        .withComments(xa, t0, annotations = TestApp.noIndexes)
        .map(a => ContractValidator.validating(a.app))
      r <- put(down, up, id, req)
    } yield {
      assertEquals(first.status, Status.Created, first.text)
      assertEquals(r.status, Status.ServiceUnavailable, r.text)
    }
  }

  dbTest("an unregistered set is 400 and never reaches the loader; a registered one calls it once") { xa =>
    for {
      calls <- IO.ref(0)
      counting = new AnnotationIndexes[IO] {
        override def lookup(assembly: Accession, set: AnnotationSetId): IO[IndexLookup] =
          calls.update(_ + 1) *> TestApp.tinyIndexes.lookup(assembly, set)
      }
      s <- stack(xa, counting)
      bad <- put(s.app, s, UUID.randomUUID(), body(600, 800, Some(claim("rna-XM_900001.1", "exon", set = "nope"))))
      afterBad <- calls.get
      none <- put(s.app, s, UUID.randomUUID(), body(600, 800, None))
      afterNone <- calls.get
      ok <- put(s.app, s, UUID.randomUUID(), body(600, 800, Some(claim("rna-XM_900001.1", "exon"))))
      afterOk <- calls.get
    } yield {
      assertEquals(bad.status, Status.BadRequest, bad.text)
      assert(bad.message.contains("No annotation set nope on this assembly"), bad.message)
      assertEquals(afterBad, 0)
      assertEquals(none.status, Status.Created, none.text)
      assertEquals(afterNone, 0)
      assertEquals(ok.status, Status.Created, ok.text)
      assertEquals(afterOk, 1)
    }
  }
}
