package genomebrowser.api

import cats.effect.IO
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.*
import org.http4s.{Method, Request, Status, Uri}

class HealthSuite extends CatsEffectSuite {
  private val app = ApiRoutes[IO].orNotFound

  private def call(method: Method, path: String) =
    app.run(Request[IO](method, Uri.unsafeFromString(path)))

  test("GET /api/v1/health returns 200 with status ok") {
    call(Method.GET, "/api/v1/health").flatMap { resp =>
      assertEquals(resp.status, Status.Ok)
      resp.as[Json].map(body => assertEquals(body, Json.obj("status" -> Json.fromString("ok"))))
    }
  }

  test("unknown path returns 404") {
    call(Method.GET, "/api/v1/nope").map(resp => assertEquals(resp.status, Status.NotFound))
  }

  test("health path without the /api/v1 prefix returns 404") {
    call(Method.GET, "/health").map(resp => assertEquals(resp.status, Status.NotFound))
  }

  test("POST /api/v1/health is not 200") {
    call(Method.POST, "/api/v1/health").map(resp => assertNotEquals(resp.status, Status.Ok))
  }
}
