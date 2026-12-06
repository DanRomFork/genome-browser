package genomebrowser.api

import cats.effect.{Async, Clock, Resource}
import cats.syntax.all.*
import fs2.io.net.Network
import genomebrowser.api.auth.{Authenticator, SessionCookies}
import genomebrowser.api.handlers.{AccountsHandlerImpl, CatalogHandlerImpl, CommentsHandlerImpl, HealthHandlerImpl}
import genomebrowser.api.middleware.{ErrorMapping, OriginCheck, RequestIds, RequestLog}
import genomebrowser.db.accounts.{AccountService, Argon2Params, Argon2PasswordHasher, SessionService}
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.db.comments.{CommentRepository, CommentService}
import genomebrowser.db.{Database, DbConfig, HealthCheck, Migrations}
import org.http4s.HttpApp
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.Server
import org.typelevel.log4cats.LoggerFactory

import java.time.temporal.ChronoUnit
import scala.concurrent.duration.*

object ApiServer {

  /** transactor -> migrate -> handlers -> middleware. No socket; used by Main and the integration test. */
  def app[F[_]: Async: LoggerFactory](db: DbConfig, auth: AuthConfig): Resource[F, HttpApp[F]] = {
    val log = LoggerFactory[F].getLoggerFromName("genomebrowser.api.ApiServer")
    Database
      .transactor[F](db)
      .evalTap(xa => Migrations.migrate[F](xa.kernel).flatMap(n => log.info(s"Flyway: $n migration(s) applied")))
      .evalMap { xa =>
        val healthLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.health")
        val now = Clock[F].realTimeInstant.map(_.truncatedTo(ChronoUnit.MICROS))
        val sessions = SessionService.database(xa, now)
        for {
          hasher <- Argon2PasswordHasher.create[F](Argon2Params.Production)
          accounts <- AccountService.database(xa, hasher, now)
        } yield httpApp(
          ApiRoutes.Handlers(
            health = new HealthHandlerImpl[F](HealthCheck.database(xa), healthLog),
            catalog = new CatalogHandlerImpl[F](CatalogRepository.database(xa)),
            accounts = new AccountsHandlerImpl[F](accounts, sessions, new SessionCookies(auth.cookieSecure)),
            comments = new CommentsHandlerImpl[F](CommentService.database(xa, now), CommentRepository.database(xa))
          ),
          new Authenticator[F](sessions),
          auth
        )
      }
  }

  /** Middleware around the routes; pure wiring. */
  def httpApp[F[_]: Async: LoggerFactory](
      handlers: ApiRoutes.Handlers[F],
      authenticator: Authenticator[F],
      auth: AuthConfig
  ): HttpApp[F] = {
    val errorLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.errors")
    val requestLog = LoggerFactory[F].getLoggerFromName("genomebrowser.api.request")
    RequestIds(
      RequestLog(requestLog)(
        ErrorMapping(errorLog)(OriginCheck(auth.allowedOrigins)(ApiRoutes(handlers, authenticator)))
      )
    )
  }

  /** app + Ember. */
  def server[F[_]: Async: Network: LoggerFactory](config: AppConfig): Resource[F, Server] = {
    val log = LoggerFactory[F].getLoggerFromName("genomebrowser.api.ApiServer")
    for {
      httpApp <- app[F](config.db, config.auth)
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
