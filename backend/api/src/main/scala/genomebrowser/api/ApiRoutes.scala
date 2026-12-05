package genomebrowser.api

import cats.effect.Async
import genomebrowser.api.generated.health.{HealthHandler, HealthResource}
import org.http4s.HttpRoutes

object ApiRoutes {
  final case class Handlers[F[_]](health: HealthHandler[F])

  def apply[F[_]: Async](handlers: Handlers[F]): HttpRoutes[F] =
    new HealthResource[F]().routes(handlers.health)
}
