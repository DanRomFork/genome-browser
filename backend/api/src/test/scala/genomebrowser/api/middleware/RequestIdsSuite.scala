package genomebrowser.api.middleware

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite
import org.http4s.dsl.io.*
import org.http4s.{HttpApp, Request, Uri}

import java.util.UUID

class RequestIdsSuite extends CatsEffectSuite {
  // Echoes the id the middleware stored on the request in the body.
  private val app: HttpApp[IO] = RequestIds(HttpApp[IO](req => Ok(RequestIds.of(req).getOrElse("none"))))

  private def get(id: Option[String]) = {
    val base = Request[IO](GET, Uri.unsafeFromString("/x"))
    val req = id.fold(base)(v => base.putHeaders(org.http4s.Header.Raw(RequestIds.HeaderName, v)))
    app.run(req).flatMap(r => r.as[String].map(b => (r.headers.get(RequestIds.HeaderName).map(_.head.value), b)))
  }

  test("absent id gets a generated UUID in header and request attribute") {
    get(None).map { case (hdr, body) =>
      val id = hdr.getOrElse(fail("no header"))
      assertEquals(UUID.fromString(id).toString, id)
      assertEquals(body, id)
    }
  }

  test("two requests get different generated ids") {
    (get(None), get(None)).mapN((a, b) => assertNotEquals(a._1, b._1))
  }

  List("abc-123", "a.b_c:d", "A" * 128).foreach { v =>
    test(s"valid id of length ${v.length} is echoed") {
      get(Some(v)).map { case (hdr, body) =>
        assertEquals(hdr, Some(v))
        assertEquals(body, v)
      }
    }
  }

  List("has space" -> "space", "x" * 129 -> "129 chars", "bad/slash" -> "slash", "" -> "empty", "é" -> "non-ascii")
    .foreach { case (v, label) =>
      test(s"invalid id ($label) is replaced by a UUID") {
        get(Some(v)).map { case (hdr, body) =>
          val id = hdr.getOrElse(fail("no header"))
          assertNotEquals(id, v)
          assertEquals(UUID.fromString(id).toString, id)
          assertEquals(body, id)
        }
      }
    }

  test("id containing a newline is never echoed") {
    // Raw header values with CR/LF cannot be built through the validated API on every path; build it directly.
    val req = Request[IO](GET, Uri.unsafeFromString("/x"))
      .putHeaders(org.http4s.Header.Raw(RequestIds.HeaderName, "a\nb"))
    app.run(req).map { r =>
      val id = r.headers.get(RequestIds.HeaderName).map(_.head.value).getOrElse(fail("no header"))
      assert(!id.contains("\n"))
      assertEquals(UUID.fromString(id).toString, id)
    }
  }
}
