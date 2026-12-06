package genomebrowser.api.middleware

import cats.effect.Async
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.generated.definitions.ErrorCode
import org.http4s.{HttpApp, HttpRoutes, MediaType, MessageFailure, Request, Response}
import org.typelevel.log4cats.Logger

object ErrorMapping {
  private val RewrittenStatuses = Set(400, 415, 422)

  def apply[F[_]: Async](logger: Logger[F])(routes: HttpRoutes[F]): HttpApp[F] =
    HttpApp[F] { req =>
      routes
        .run(req)
        .semiflatMap(rewritePlainText[F])
        .value
        .map(_.getOrElse(notFound[F](req)))
        .handleErrorWith(recover(logger, req))
    }

  private def notFound[F[_]](req: Request[F]): Response[F] =
    ApiErrors.response[F](ErrorCode.NotFound, s"No route for ${req.method.name} ${req.uri.path.renderString}")

  private def recover[F[_]: Async](logger: Logger[F], req: Request[F])(e: Throwable): F[Response[F]] =
    e match {
      case mf: MessageFailure =>
        Async[F].pure(ApiErrors.response[F](ErrorCode.InvalidRequest, mf.message))
      case _ =>
        val rid = RequestIds.of(req).getOrElse("-")
        logger
          .error(e)(s"Unhandled error ${req.method.name} ${req.uri.path.renderString} rid=$rid")
          .as(ApiErrors.response[F](ErrorCode.Internal, "Internal server error"))
    }

  private def rewritePlainText[F[_]: Async](resp: Response[F]): F[Response[F]] = {
    // Guardrail's decode failures are plain text, or have no Content-Type at all (wrong-shaped JSON).
    val plain = resp.contentType.forall(_.mediaType == MediaType.text.plain)
    if (plain && RewrittenStatuses.contains(resp.status.code))
      resp.bodyText.compile.string.map(text => ApiErrors.response[F](ErrorCode.InvalidRequest, text))
    else Async[F].pure(resp)
  }
}
