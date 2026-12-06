package genomebrowser.api.middleware

import cats.Monad
import cats.data.{Kleisli, OptionT}
import genomebrowser.api.ApiErrors
import genomebrowser.api.generated.definitions.ErrorCode
import org.http4s.{HttpRoutes, Method}
import org.typelevel.ci.*

/** CSRF defence on top of SameSite: every unsafe request must carry an allowed Origin, before routing or DB access. */
object OriginCheck {
  private val Safe = Set(Method.GET, Method.HEAD, Method.OPTIONS)

  def apply[F[_]: Monad](allowed: Set[String])(routes: HttpRoutes[F]): HttpRoutes[F] =
    Kleisli { req =>
      val origins = req.headers.get(ci"Origin").map(_.map(_.value).toList).getOrElse(Nil)
      if (Safe.contains(req.method) || origins.sizeIs == 1 && allowed.contains(origins.head)) routes.run(req)
      else OptionT.pure[F](ApiErrors.response[F](ErrorCode.Forbidden, "Origin not allowed"))
    }
}
