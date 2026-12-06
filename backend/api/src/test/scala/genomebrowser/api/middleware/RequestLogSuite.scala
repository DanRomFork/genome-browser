package genomebrowser.api.middleware

import cats.effect.IO
import munit.CatsEffectSuite
import org.http4s.dsl.io.*
import org.http4s.{HttpRoutes, Request, Uri}
import org.typelevel.log4cats.testing.TestingLogger

class RequestLogSuite extends CatsEffectSuite {
  private val routes = HttpRoutes.of[IO] {
    case GET -> Root / "x"    => Ok("hi")
    case GET -> Root / "boom" => IO.raiseError(new RuntimeException("kaboom"))
  }

  private def run(path: String, req: Request[IO] => Request[IO] = identity) =
    for {
      reqLog <- IO(TestingLogger.impl[IO]())
      errLog <- IO(TestingLogger.impl[IO]())
      app = RequestIds(RequestLog[IO](reqLog)(ErrorMapping[IO](errLog)(routes)))
      resp <- app.run(req(Request[IO](GET, Uri.unsafeFromString(path))))
      logged <- reqLog.logged
    } yield (resp, logged)

  test("exactly one INFO line with method, path, status and the response request id") {
    run("/x").map { case (resp, logged) =>
      assertEquals(logged.size, 1)
      val line = logged.head match {
        case l: TestingLogger.INFO => l.message
        case other                 => fail(s"expected INFO, got $other")
      }
      val rid = resp.headers.get(RequestIds.HeaderName).map(_.head.value).getOrElse(fail("no rid"))
      assert(line.startsWith("GET /x 200 "), line)
      assert(line.matches("""GET /x 200 \d+ms rid=.+"""), line)
      assert(line.endsWith(s"rid=$rid"), line)
    }
  }

  test("an incoming valid request id is the one logged") {
    run("/x", _.putHeaders(org.http4s.Header.Raw(RequestIds.HeaderName, "my-id-1"))).map { case (_, logged) =>
      assert(logged.head.message.endsWith("rid=my-id-1"))
    }
  }

  test("query string (token) is not logged") {
    run("/x?token=zz-secret-QQ").map { case (_, logged) =>
      assertEquals(logged.size, 1)
      val msg = logged.head.message
      assert(!msg.contains("token"), msg)
      assert(!msg.contains("zz-secret-QQ"), msg)
      assert(msg.contains(" /x "), msg)
    }
  }

  test("headers are not logged") {
    run("/x", _.putHeaders(org.http4s.Header.Raw(org.typelevel.ci.CIString("Authorization"), "Bearer topsecret")))
      .map { case (_, logged) => assert(!logged.head.message.contains("topsecret")) }
  }

  test("a raised error still produces one line with status 500") {
    run("/boom").map { case (resp, logged) =>
      assertEquals(resp.status.code, 500)
      assertEquals(logged.size, 1)
      assert(logged.head.message.startsWith("GET /boom 500 "), logged.head.message)
    }
  }

  test("an unmatched path logs one line with 404") {
    run("/nope").map { case (_, logged) =>
      assertEquals(logged.size, 1)
      assert(logged.head.message.startsWith("GET /nope 404 "))
    }
  }

  test("one line with status 500 when the inner app raises directly") {
    for {
      log <- IO(TestingLogger.impl[IO]())
      app = RequestIds(RequestLog[IO](log)(org.http4s.HttpApp[IO](_ => IO.raiseError(new RuntimeException("direct")))))
      r <- app.run(Request[IO](GET, Uri.unsafeFromString("/z"))).attempt
      logged <- log.logged
    } yield {
      assertEquals(logged.size, 1)
      assert(logged.head.message.startsWith("GET /z 500 "), logged.head.message)
      assert(!logged.head.message.contains("direct"))
      r.foreach(resp => assertEquals(resp.status.code, 500))
    }
  }
}
