package genomebrowser.api

import cats.effect.IO
import doobie.Transactor
import genomebrowser.api.contract.ContractValidator
import genomebrowser.api.handlers.{CatalogHandlerImpl, HealthHandlerImpl}
import genomebrowser.db.HealthCheck
import genomebrowser.db.catalog.{CatalogRegistrar, CatalogRepository, RegistrationResult}
import genomebrowser.domain.catalog.*
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import io.circe.syntax.*
import org.http4s.circe.*
import org.http4s.{HttpApp, Method, Request, Status, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

import java.time.OffsetDateTime

class CatalogSuite extends DatabaseSuite {
  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  private def ok[A](e: Either[CatalogError, A]): A = e.fold(x => fail(x.message), identity)

  private def app(xa: Transactor[IO]): HttpApp[IO] =
    ContractValidator.validating(
      ApiServer.httpApp[IO](
        ApiRoutes.Handlers(
          new HealthHandlerImpl[IO](HealthCheck.database(xa), NoOpFactory[IO].getLoggerFromName("health")),
          new CatalogHandlerImpl[IO](CatalogRepository.database(xa))
        )
      )
    )

  private def register(xa: Transactor[IO], r: AssemblyRegistration): IO[Unit] =
    CatalogRegistrar.database[IO](xa).register(r).map {
      case _: RegistrationResult.Registered => ()
      case other                            => fail(s"registration did not succeed: $other")
    }

  private def registration(
      accession: String,
      taxonId: Int,
      organism: String,
      slug: String = "ncbi-refseq-test1",
      release: String = "TEST1"
  ): AssemblyRegistration =
    AssemblyRegistration
      .from(
        ok(Accession.from(accession)),
        "asm-" + accession,
        "NCBI RefSeq",
        Organism(organism, ok(TaxonId.from(taxonId))),
        List(RefSequence(ok(SequenceName.from("seq1")), 100L, List(ok(SequenceName.from("a1"))))),
        NewAnnotationSet(ok(AnnotationSetId.from(slug)), "NCBI RefSeq", release)
      )
      .fold(es => fail(es.map(_.message).mkString("; ")), identity)

  private def list(xa: Transactor[IO]): IO[(Status, Json)] =
    app(xa).run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/assemblies"))).flatMap { r =>
      r.as[Json].map(r.status -> _)
    }

  private val Rfc3339Utc = """^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$""".r

  /** Checks every imported_at is a UTC RFC 3339 timestamp, and strips it for exact comparison. */
  private def stripImportedAt(json: Json): Json = {
    val c = json.hcursor.downField("assemblies")
    val stamps = c.values.toList.flatten
      .flatMap(_.hcursor.downField("annotation_sets").values.toList.flatten)
      .flatMap(
        _.hcursor.get[String]("imported_at").toOption
      )
    stamps.foreach { s =>
      assert(Rfc3339Utc.matches(s), s"not RFC 3339 UTC: $s")
      OffsetDateTime.parse(s)
    }
    json.hcursor
      .downField("assemblies")
      .withFocus(
        _.mapArray(
          _.map(a =>
            a.hcursor
              .downField("annotation_sets")
              .withFocus(_.mapArray(_.map(s => s.mapObject(_.remove("imported_at")))))
              .top
              .getOrElse(a)
          )
        )
      )
      .top
      .getOrElse(json)
  }

  private def names(json: Json): List[String] =
    json.hcursor.downField("assemblies").values.toList.flatten.flatMap(_.hcursor.get[String]("accession").toOption)

  dbTest("empty catalog returns an empty assemblies array") { xa =>
    list(xa).map { case (status, json) =>
      assertEquals(status, Status.Ok)
      assertEquals(json, Json.obj("assemblies" -> Json.arr()))
    }
  }

  dbTest("tiny fixture returns the exact JSON with sequence order, alias order and is_default") { xa =>
    val expected = Json.obj(
      "assemblies" -> Json.arr(
        Json.obj(
          "accession" -> "GCF_000000001.1".asJson,
          "name" -> "spike".asJson,
          "source" -> "NCBI RefSeq".asJson,
          "organism" -> Json.obj("scientific_name" -> "Spikeus testensis".asJson, "taxon_id" -> 900000.asJson),
          "sequences" -> Json.arr(
            Json.obj(
              "name" -> "NC_000001.1".asJson,
              "length" -> 5000.asJson,
              "aliases" -> List("1", "CM900001.1", "chr1").asJson
            ),
            Json.obj(
              "name" -> "NC_000002.1".asJson,
              "length" -> 3000.asJson,
              "aliases" -> List("2", "CM900002.1", "chr2").asJson
            ),
            Json.obj(
              "name" -> "NW_000003.1".asJson,
              "length" -> 800.asJson,
              "aliases" -> List("scaffold3", "JAAAAA900003.1").asJson
            )
          ),
          "annotation_sets" -> Json.arr(
            Json.obj(
              "id" -> "ncbi-refseq-test1".asJson,
              "source" -> "NCBI RefSeq".asJson,
              "release" -> "TEST1".asJson,
              "is_default" -> true.asJson
            )
          )
        )
      )
    )
    for {
      _ <- register(xa, CatalogFixtures.tiny)
      res <- list(xa)
    } yield {
      assertEquals(res._1, Status.Ok)
      assertEquals(stripImportedAt(res._2), expected)
    }
  }

  dbTest("assemblies come back sorted by scientific name then accession") { xa =>
    for {
      _ <- register(xa, CatalogFixtures.tiny) // Spikeus testensis, GCF_000000001.1
      _ <- register(xa, registration("GCF_000000009.1", 1, "Aaa bbb"))
      _ <- register(xa, registration("GCF_000000000.1", 2, "Spikeus testensis"))
      res <- list(xa)
    } yield assertEquals(names(res._2), List("GCF_000000009.1", "GCF_000000000.1", "GCF_000000001.1"))
  }

  dbTest("a second release appears with is_default false after the first") { xa =>
    val second = AssemblyRegistration
      .from(
        CatalogFixtures.tiny.accession,
        CatalogFixtures.tiny.name,
        CatalogFixtures.tiny.source,
        CatalogFixtures.tiny.organism,
        CatalogFixtures.tiny.sequences,
        NewAnnotationSet(ok(AnnotationSetId.from("ncbi-refseq-test2")), "NCBI RefSeq", "TEST2")
      )
      .fold(es => fail(es.map(_.message).mkString("; ")), identity)
    for {
      _ <- register(xa, CatalogFixtures.tiny)
      _ <- register(xa, second)
      res <- list(xa)
    } yield {
      assertEquals(res._1, Status.Ok)
      val sets = res._2.hcursor.downField("assemblies").downArray.downField("annotation_sets").values.toList.flatten
      assertEquals(sets.map(_.hcursor.get[String]("id")), List(Right("ncbi-refseq-test1"), Right("ncbi-refseq-test2")))
      assertEquals(sets.map(_.hcursor.get[Boolean]("is_default")), List(Right(true), Right(false)))
      assertEquals(names(res._2), List("GCF_000000001.1"))
    }
  }
}
