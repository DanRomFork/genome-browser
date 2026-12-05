package genomebrowser.api

import cats.effect.IO
import genomebrowser.api.contract.ContractValidator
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
import org.typelevel.log4cats.testing.TestingLogger

class HealthSuite extends CatsEffectSuite {
  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  private def stub(result: IO[Unit]): HealthCheck[IO] = new HealthCheck[IO] {
    override def check: IO[Unit] = result
  }

  private val emptyCatalog: CatalogRepository[IO] = new CatalogRepository[IO] {
    override def listAssemblies: IO[List[Assembly]] = IO.pure(Nil)
    override def findAssembly(accession: Accession): IO[Option[Assembly]] = IO.pure(None)
  }

  private def plainAppWith(check: IO[Unit], log: TestingLogger[IO]) =
    ApiServer.httpApp[IO](
      ApiRoutes.Handlers(new HealthHandlerImpl[IO](stub(check), log), new CatalogHandlerImpl[IO](emptyCatalog))
    )

  // Every documented exchange is checked against api/openapi.yaml.
  private def appWith(check: IO[Unit], log: TestingLogger[IO]) =
    ContractValidator.validating(plainAppWith(check, log))

  private val app = appWith(IO.unit, TestingLogger.impl[IO]())
  private val plainApp = plainAppWith(IO.unit, TestingLogger.impl[IO]())

  private def call(method: Method, path: String) =
    app.run(Request[IO](method, Uri.unsafeFromString(path)))

  private def plainCall(method: Method, path: String) =
    plainApp.run(Request[IO](method, Uri.unsafeFromString(path)))

  test("failing health check returns 503 unavailable, hides the cause and logs one WARN") {
    for {
      log <- IO(TestingLogger.impl[IO]())
      resp <- appWith(IO.raiseError(new RuntimeException("db-secret")), log).run(
        Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health"))
      )
      text <- resp.as[String]
      json <- resp.as[Json]
      logged <- log.logged
    } yield {
      assertEquals(resp.status, Status.ServiceUnavailable)
      assert(resp.contentType.exists(_.mediaType == org.http4s.MediaType.application.json), resp.contentType.toString)
      val err = json.as[ApiError].fold(throw _, identity)
      assertEquals(err.error.code, ErrorCode.Unavailable)
      assertEquals(err.error.message, "Database unavailable")
      assert(!text.contains("db-secret"), text)
      assertEquals(logged.collect { case w: TestingLogger.WARN => w }.size, 1)
    }
  }

  test("healthy check logs nothing at WARN") {
    for {
      log <- IO(TestingLogger.impl[IO]())
      resp <- appWith(IO.unit, log).run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health")))
      logged <- log.logged
    } yield {
      assertEquals(resp.status, Status.Ok)
      assert(logged.isEmpty, logged.toString)
    }
  }

  test("GET /api/v1/health returns 200 with status ok") {
    call(Method.GET, "/api/v1/health").flatMap { resp =>
      assertEquals(resp.status, Status.Ok)
      resp.as[Json].map(body => assertEquals(body, Json.obj("status" -> Json.fromString("ok"))))
    }
  }

  test("unknown path returns 404 with an ApiError body") {
    plainCall(Method.GET, "/api/v1/nope").flatMap { resp =>
      assertEquals(resp.status, Status.NotFound)
      resp.as[Json].map { json =>
        val err = json.as[ApiError].fold(throw _, identity)
        assertEquals(err.error.code, ErrorCode.NotFound)
      }
    }
  }

  test("health path without the /api/v1 prefix returns 404 with an ApiError body") {
    plainCall(Method.GET, "/health").flatMap { resp =>
      assertEquals(resp.status, Status.NotFound)
      resp.as[Json].map(json => assertEquals(json.hcursor.downField("error").get[String]("code"), Right("not_found")))
    }
  }

  test("POST /api/v1/health is not 200") {
    plainCall(Method.POST, "/api/v1/health").map(resp => assertNotEquals(resp.status, Status.Ok))
  }
}
