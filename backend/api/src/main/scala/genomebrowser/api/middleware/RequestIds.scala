package genomebrowser.api.middleware

import cats.effect.Sync
import cats.effect.std.UUIDGen
import org.http4s.server.middleware.RequestId
import org.http4s.{HttpApp, Request}
import org.typelevel.ci.*

object RequestIds {
  val HeaderName: CIString = ci"X-Request-ID"

  private val Valid = "^[A-Za-z0-9._:-]{1,128}$".r

  def apply[F[_]: Sync](app: HttpApp[F]): HttpApp[F] = {
    // UUIDGen.fromSync is deprecated; a plain random UUID is enough for log correlation.
    implicit val uuids: UUIDGen[F] = new UUIDGen[F] {
      def randomUUID: F[java.util.UUID] = Sync[F].delay(java.util.UUID.randomUUID())
    }
    val withId = RequestId.httpApp(headerName = HeaderName)(app)
    HttpApp[F] { req =>
      val ok = req.headers.get(HeaderName).forall(_.forall(h => Valid.matches(h.value)))
      withId.run(if (ok) req else req.removeHeader(HeaderName))
    }
  }

  def of[F[_]](req: Request[F]): Option[String] = req.attributes.lookup(RequestId.requestIdAttrKey)
}
