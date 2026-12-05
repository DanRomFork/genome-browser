package genomebrowser.api

import cats.effect.{Async, Resource}
import cats.syntax.all.*
import fs2.io.net.Network
import genomebrowser.api.handlers.{CatalogHandlerImpl, HealthHandlerImpl}
import genomebrowser.api.middleware.{ErrorMapping, RequestIds, RequestLog}
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.db.{Database, DbConfig, HealthCheck, Migrations}
import org.http4s.HttpApp
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.Server
import org.typelevel.log4cats.LoggerFactory

import scala.concurrent.duration.*

object ApiServer {

  /** transactor -> migrate -> handlers -> middleware. No socket; used by Main and the integration test. */
  def app[F[_]: Async: LoggerFactory](db: DbConfig): Resource[F, HttpApp[F]] = {
    val log = LoggerFactory[F].getLoggerFromName("genomebrowser.api.ApiServer")
    Database
      .transactor[F](db)
      .evalTap(xa => Migrations.migrate[F](xa.kernel).flatMap(n => log.info(s"Flyway: $n migration(s) applied")))
      .map { xa =>
        val healthLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.health")
        httpApp(
          ApiRoutes.Handlers(
            health = new HealthHandlerImpl[F](HealthCheck.database(xa), healthLog),
            catalog = new CatalogHandlerImpl[F](CatalogRepository.database(xa))
          )
        )
      }
  }

  /** Middleware around the routes; pure wiring. */
  def httpApp[F[_]: Async: LoggerFactory](handlers: ApiRoutes.Handlers[F]): HttpApp[F] = {
    val errorLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.errors")
    val requestLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.request")
    RequestIds(RequestLog(requestLog)(ErrorMapping(errorLog)(ApiRoutes(handlers))))
  }

  /** app + Ember. */
  def server[F[_]: Async: Network: LoggerFactory](config: AppConfig): Resource[F, Server] = {
    val log = LoggerFactory[F].getLoggerFromName("genomebrowser.api.ApiServer")
    for {
      httpApp <- app[F](config.db)
      server <- EmberServerBuilder
        .default[F]
        .withHost(config.server.host)
        .withPort(config.server.port)
        .withHttpApp(httpApp)
        .withShutdownTimeout(5.seconds)
        .build
      _ <- Resource.eval(log.info(s"Listening on ${server.address}; database ${config.db.safeUrl}"))
    } yield server
  }
}
