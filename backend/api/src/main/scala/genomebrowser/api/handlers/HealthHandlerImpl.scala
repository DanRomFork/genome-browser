package genomebrowser.api.handlers

import cats.Applicative
import genomebrowser.api.generated.definitions.Health
import genomebrowser.api.generated.health.HealthHandler
import genomebrowser.api.generated.health.HealthResource.GetHealthResponse

final class HealthHandlerImpl[F[_]: Applicative] extends HealthHandler[F] {
  override def getHealth(respond: GetHealthResponse.type)(): F[GetHealthResponse] =
    Applicative[F].pure[GetHealthResponse](respond.Ok(Health(Health.Status.Ok)))
}
