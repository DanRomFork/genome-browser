package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import genomebrowser.api.contract.ContractValidator
import genomebrowser.api.generated.definitions.{ApiError, ErrorCode}
import genomebrowser.api.handlers.{CatalogHandlerImpl, HealthHandlerImpl}
import genomebrowser.db.HealthCheck
import genomebrowser.db.catalog.{CatalogRegistrar, CatalogRepository, RegistrationResult}
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import org.http4s.circe.*
import org.http4s.{HttpApp, Method, Request, Status, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

class JBrowseConfigSuite extends DatabaseSuite {
  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  private def app(xa: Transactor[IO]): HttpApp[IO] =
    ContractValidator.validating(
      ApiServer.httpApp[IO](
        ApiRoutes.Handlers(
          new HealthHandlerImpl[IO](HealthCheck.database(xa), NoOpFactory[IO].getLoggerFromName("health")),
          new CatalogHandlerImpl[IO](CatalogRepository.database(xa))
        )
      )
    )

  private def get(xa: Transactor[IO], asm: String): IO[(Status, Json)] =
    app(xa).run(Request[IO](Method.GET, Uri.unsafeFromString(s"/api/v1/assemblies/$asm/jbrowse-config"))).flatMap { r =>
      r.as[Json].map(r.status -> _)
    }

  private def seed(xa: Transactor[IO]): IO[Unit] =
    CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny).map {
      case _: RegistrationResult.Registered => ()
      case other                            => fail(s"registration did not succeed: $other")
    }

  private def assertNotFound(res: (Status, Json)): String = {
    assertEquals(res._1, Status.NotFound)
    val err = res._2.as[ApiError].fold(throw _, identity)
    assertEquals(err.error.code, ErrorCode.NotFound)
    assert(err.error.message.nonEmpty)
    err.error.message
  }

  dbTest("known accession returns the exact jbrowse config for the tiny fixture") { xa =>
    for {
      _ <- seed(xa)
      res <- get(xa, "GCF_000000001.1")
    } yield {
      assertEquals(res._1, Status.Ok)
      assertEquals(res._2, JBrowseConfigGolden.tiny)
    }
  }

  dbTest("unknown accession gives 404 not_found") { xa =>
    for {
      _ <- seed(xa)
      res <- get(xa, "GCF_000000002.1")
    } yield assert(assertNotFound(res).contains("GCF_0000000"), "message names the accession")
  }

  dbTest("unknown accession in an empty catalog gives 404 not_found") { xa =>
    get(xa, "GCF_000000001.1").map(r => assert(assertNotFound(r).contains("GCF_000000001.1")))
  }

  dbTest("the version is part of the accession: a different version is 404") { xa =>
    for {
      _ <- seed(xa)
      res <- get(xa, "GCF_000000001.2")
    } yield assert(assertNotFound(res).contains("GCF_0000000"), "message names the accession")
  }

  dbTest("malformed asm values give 404 not_found, not 400 or 500") { xa =>
    seed(xa) *> List("nope", "GCF_1", "gcf_000000001.1", "GCF_000000001", "GCF_000000001.1x")
      .traverse(asm => get(xa, asm).map(r => asm -> r))
      .map(_.foreach { case (asm, r) => assert(!assertNotFound(r).contains(asm), s"message echoes $asm") })
  }

  dbTest("a url-encoded asm that does not decode to a real accession is 404") { xa =>
    get(xa, "GCF_000000001.1%00").map(assertNotFound(_)).void *>
      get(xa, "%27%3B%20DROP%20TABLE%20assembly%3B--").map(assertNotFound(_)).void
  }
}
