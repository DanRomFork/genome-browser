package genomebrowser.api.middleware

import cats.effect.kernel.Outcome
import cats.effect.syntax.all.*
import cats.effect.{Async, Clock}
import cats.syntax.all.*
import org.http4s.HttpApp
import org.typelevel.log4cats.Logger

object RequestLog {

  /** One INFO line per request, including errors and cancellation. Duration is time to response headers, not body. */
  def apply[F[_]: Async](logger: Logger[F])(app: HttpApp[F]): HttpApp[F] =
    HttpApp[F] { req =>
      Clock[F].monotonic.flatMap { start =>
        def line(status: String): F[Unit] =
          Clock[F].monotonic.flatMap { end =>
            val rid = RequestIds.of(req).getOrElse("-")
            logger.info(s"${req.method.name} ${req.uri.path.renderString} $status ${(end - start).toMillis}ms rid=$rid")
          }
        app.run(req).guaranteeCase {
          case Outcome.Succeeded(fa) => fa.flatMap(resp => line(resp.status.code.toString))
          case Outcome.Errored(_)    => line("500")
          case Outcome.Canceled()    => line("cancelled")
        }
      }
    }
}
