package genomebrowser.api.middleware

import cats.effect.IO
import genomebrowser.api.ApiErrors
import genomebrowser.api.generated.definitions.{ApiError, ErrorCode}
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.CirceEntityDecoder.*
import org.http4s.dsl.io.*
import org.http4s.headers.`Content-Type`
import org.http4s.{
  HttpRoutes,
  InvalidMessageBodyFailure,
  MalformedMessageBodyFailure,
  MediaType,
  Request,
  Response,
  Status,
  Uri
}
import org.typelevel.log4cats.testing.TestingLogger

class ErrorMappingSuite extends CatsEffectSuite {
  private def run(routes: HttpRoutes[IO], path: String = "/x", method: org.http4s.Method = GET) =
    IO(TestingLogger.impl[IO]()).flatMap { log =>
      val app = RequestIds(ErrorMapping[IO](log)(routes))
      app.run(Request[IO](method, Uri.unsafeFromString(path))).map(r => (r, log))
    }

  private def isJson(r: Response[IO]) =
    assertEquals(r.contentType.map(_.mediaType), Some(MediaType.application.json))

  test("unknown path -> 404 not_found ApiError with request id header") {
    run(HttpRoutes.empty[IO], "/api/v1/nope").flatMap { case (r, _) =>
      assertEquals(r.status, Status.NotFound)
      isJson(r)
      assert(r.headers.get(RequestIds.HeaderName).isDefined)
      r.as[ApiError].map { e =>
        assertEquals(e.error.code, ErrorCode.NotFound)
        assertEquals(e.error.message, "No route for GET /api/v1/nope")
      }
    }
  }

  test("raised RuntimeException -> 500 internal without exception text or stack, and logs an error") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" => IO.raiseError(new RuntimeException("secret-detail")) }
    run(routes).flatMap { case (r, log) =>
      assertEquals(r.status, Status.InternalServerError)
      for {
        json <- r.as[Json]
        text = json.noSpaces
        e <- IO.fromEither(json.as[ApiError])
        logged <- log.logged
      } yield {
        assertEquals(e.error.code, ErrorCode.Internal)
        assertEquals(e.error.message, "Internal server error")
        assert(!text.contains("secret-detail"))
        assert(!text.contains("at genomebrowser"))
        val errors = logged.collect { case TestingLogger.ERROR(_, t) => t }
        assertEquals(errors.size, 1)
        assert(errors.head.exists(_.getMessage == "secret-detail"))
      }
    }
  }

  test("raised MalformedMessageBodyFailure -> 400 invalid_request") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" =>
      IO.raiseError(MalformedMessageBodyFailure("bad json", Some(new RuntimeException("cause-detail"))))
    }
    run(routes).flatMap { case (r, _) =>
      assertEquals(r.status, Status.BadRequest)
      r.as[Json].map { json =>
        val text = json.noSpaces
        val e = json.as[ApiError].fold(err => throw err, e => e)
        assertEquals(e.error.code, ErrorCode.InvalidRequest)
        assert(!text.contains("cause-detail"))
      }
    }
  }

  test("422 text/plain response is rewritten to 400 invalid_request ApiError") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" =>
      IO.pure(InvalidMessageBodyFailure("x").toHttpResponse[IO](org.http4s.HttpVersion.`HTTP/1.1`))
    }
    run(routes).flatMap { case (r, _) =>
      assertEquals(r.status, Status.BadRequest)
      isJson(r)
      r.as[ApiError].map(e => assertEquals(e.error.code, ErrorCode.InvalidRequest))
    }
  }

  test("handler JSON 503 ApiError passes through untouched") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" =>
      IO.pure(ApiErrors.response[IO](ErrorCode.Unavailable, "db down"))
    }
    run(routes).flatMap { case (r, _) =>
      assertEquals(r.status, Status.ServiceUnavailable)
      r.as[ApiError].map { e =>
        assertEquals(e.error.code, ErrorCode.Unavailable)
        assertEquals(e.error.message, "db down")
      }
    }
  }

  test("plain text 200 and JSON 400 are not rewritten") {
    val routes = HttpRoutes.of[IO] {
      case GET -> Root / "x" => Ok("hello")
      case GET -> Root / "y" => IO.pure(ApiErrors.response[IO](ErrorCode.InvalidRequest, "mine"))
    }
    for {
      a <- run(routes, "/x")
      t <- a._1.bodyText.compile.string
      b <- run(routes, "/y")
      e <- b._1.as[ApiError]
    } yield {
      assertEquals(a._1.status, Status.Ok)
      assertEquals(t, "hello")
      assertEquals(e.error.message, "mine")
    }
  }

  test("plain text 404 from a route is not rewritten (only 400/415/422)") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" =>
      IO.pure(Response[IO](Status.NotFound).withEntity("plain").withContentType(`Content-Type`(MediaType.text.plain)))
    }
    run(routes).flatMap { case (r, _) => r.bodyText.compile.string.map(t => assertEquals(t, "plain")) }
  }

  test("422 text/plain with a failing body stream still yields a JSON 500 internal ApiError") {
    val routes = HttpRoutes.of[IO] { case GET -> Root / "x" =>
      IO.pure(
        Response[IO](Status.UnprocessableContent)
          .withEntity(fs2.Stream.raiseError[IO](new RuntimeException("stream-secret")).covaryOutput[Byte])
          .withContentType(`Content-Type`(MediaType.text.plain))
      )
    }
    run(routes).flatMap { case (r, _) =>
      assertEquals(r.status, Status.InternalServerError)
      isJson(r)
      r.as[Json].map { json =>
        assert(!json.noSpaces.contains("stream-secret"))
        assertEquals(json.as[ApiError].fold(e => throw e, identity).error.code, ErrorCode.Internal)
      }
    }
  }
}
