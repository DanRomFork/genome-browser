package genomebrowser.api.handlers

import cats.effect.Async
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.generated.definitions.{ErrorCode, Health}
import genomebrowser.api.generated.health.HealthHandler
import genomebrowser.api.generated.health.HealthResource.GetHealthResponse
import genomebrowser.db.HealthCheck
import org.typelevel.log4cats.Logger

final class HealthHandlerImpl[F[_]: Async](healthCheck: HealthCheck[F], log: Logger[F]) extends HealthHandler[F] {
  override def getHealth(respond: GetHealthResponse.type)(): F[GetHealthResponse] =
    healthCheck.check.attempt.flatMap {
      case Right(_) => Async[F].pure[GetHealthResponse](respond.Ok(Health(Health.Status.Ok)))
      case Left(e)  =>
        log
          .warn(s"Health check failed: ${e.getClass.getName}: ${e.getMessage}")
          .as[GetHealthResponse](
            respond.ServiceUnavailable(ApiErrors.body(ErrorCode.members.Unavailable, "Database unavailable"))
          )
    }
}
