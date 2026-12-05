package genomebrowser.api

import cats.effect.Async
import cats.syntax.all.*
import genomebrowser.api.generated.catalog.{CatalogHandler, CatalogResource}
import genomebrowser.api.generated.health.{HealthHandler, HealthResource}
import org.http4s.HttpRoutes

object ApiRoutes {
  final case class Handlers[F[_]](health: HealthHandler[F], catalog: CatalogHandler[F])

  def apply[F[_]: Async](handlers: Handlers[F]): HttpRoutes[F] =
    new HealthResource[F]().routes(handlers.health) <+> new CatalogResource[F]().routes(handlers.catalog)
}
