package genomebrowser.api

import cats.effect.Async
import genomebrowser.api.generated.health.HealthResource
import genomebrowser.api.handlers.HealthHandlerImpl
import org.http4s.HttpRoutes

object ApiRoutes {
  def apply[F[_]: Async]: HttpRoutes[F] =
    new HealthResource[F]().routes(new HealthHandlerImpl[F])
}
