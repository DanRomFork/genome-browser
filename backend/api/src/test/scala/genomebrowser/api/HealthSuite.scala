package genomebrowser.api

import cats.effect.IO
import genomebrowser.api.generated.definitions.{ApiError, ErrorCode}
import genomebrowser.api.handlers.HealthHandlerImpl
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.*
import org.http4s.{Method, Request, Status, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

class HealthSuite extends CatsEffectSuite {
  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  private val app = ApiServer.httpApp[IO](ApiRoutes.Handlers(new HealthHandlerImpl[IO]))

  private def call(method: Method, path: String) =
    app.run(Request[IO](method, Uri.unsafeFromString(path)))

  test("GET /api/v1/health returns 200 with status ok") {
    call(Method.GET, "/api/v1/health").flatMap { resp =>
      assertEquals(resp.status, Status.Ok)
      resp.as[Json].map(body => assertEquals(body, Json.obj("status" -> Json.fromString("ok"))))
    }
  }

  test("unknown path returns 404 with an ApiError body") {
    call(Method.GET, "/api/v1/nope").flatMap { resp =>
      assertEquals(resp.status, Status.NotFound)
      resp.as[Json].map { json =>
        val err = json.as[ApiError].fold(throw _, identity)
        assertEquals(err.error.code, ErrorCode.NotFound)
      }
    }
  }

  test("health path without the /api/v1 prefix returns 404 with an ApiError body") {
    call(Method.GET, "/health").flatMap { resp =>
      assertEquals(resp.status, Status.NotFound)
      resp.as[Json].map(json => assertEquals(json.hcursor.downField("error").get[String]("code"), Right("not_found")))
    }
  }

  test("POST /api/v1/health is not 200") {
    call(Method.POST, "/api/v1/health").map(resp => assertNotEquals(resp.status, Status.Ok))
  }
}
