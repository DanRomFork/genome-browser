package genomebrowser.api

import cats.effect.IO
import genomebrowser.api.generated.definitions.{ApiError, ErrorCode}
import genomebrowser.api.handlers.{CatalogHandlerImpl, HealthHandlerImpl}
import genomebrowser.db.HealthCheck
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.domain.catalog.{Accession, Assembly}
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.*
import org.http4s.{Method, Request, Status, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

class CatalogFailureSuite extends CatsEffectSuite {
  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  private val failing: CatalogRepository[IO] = new CatalogRepository[IO] {
    override def listAssemblies: IO[List[Assembly]] = IO.raiseError(new RuntimeException("db-secret"))
    override def findAssembly(accession: Accession): IO[Option[Assembly]] =
      IO.raiseError(new RuntimeException("db-secret"))
  }

  // Plain app: a 500 is deliberately not documented in the contract.
  private val app = ApiServer.httpApp[IO](
    ApiRoutes.Handlers(
      new HealthHandlerImpl[IO](
        new HealthCheck[IO] { override def check: IO[Unit] = IO.unit },
        NoOpFactory[IO].getLoggerFromName("health")
      ),
      new CatalogHandlerImpl[IO](failing)
    )
  )

  test("a failing repository gives 500 internal and hides the cause") {
    for {
      resp <- app.run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/assemblies")))
      text <- resp.as[String]
      json <- resp.as[Json]
    } yield {
      assertEquals(resp.status, Status.InternalServerError)
      assert(!text.contains("db-secret"), text)
      assertEquals(json.as[ApiError].fold(throw _, identity).error.code, ErrorCode.Internal)
    }
  }

  test("a failing repository on jbrowse-config gives 500 internal and hides the cause") {
    for {
      resp <- app.run(
        Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/assemblies/GCF_000000001.1/jbrowse-config"))
      )
      text <- resp.as[String]
      json <- resp.as[Json]
    } yield {
      assertEquals(resp.status, Status.InternalServerError)
      assert(!text.contains("db-secret"), text)
      assertEquals(json.as[ApiError].fold(throw _, identity).error.code, ErrorCode.Internal)
    }
  }

  test("a malformed asm is 404 not_found without reaching the repository or echoing the input") {
    for {
      resp <- app.run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/assemblies/nope/jbrowse-config")))
      text <- resp.as[String]
      json <- resp.as[Json]
    } yield {
      assertEquals(resp.status, Status.NotFound)
      assert(!text.contains("nope"), text)
      assert(!text.contains("db-secret"), text)
      assertEquals(json.as[ApiError].fold(throw _, identity).error.code, ErrorCode.NotFound)
    }
  }
}
