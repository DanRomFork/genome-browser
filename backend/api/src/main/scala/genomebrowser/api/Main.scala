package genomebrowser.api

import cats.effect.{ExitCode, IO, IOApp}
import genomebrowser.db.ConfigError
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.slf4j.Slf4jFactory

object Main extends IOApp {
  implicit val logging: LoggerFactory[IO] = Slf4jFactory.create[IO]

  private val logger = logging.getLoggerFromName("genomebrowser.api.Main")

  override def run(args: List[String]): IO[ExitCode] =
    AppConfig
      .load[IO]
      .toResource
      .flatMap(ApiServer.server[IO])
      .allocated
      .attempt
      .flatMap {
        case Right((_, release)) =>
          IO.never[ExitCode].guarantee(release).handleErrorWith { e =>
            logger.error(e)("API stopped with an error").as(ExitCode.Error)
          }
        case Left(e: ConfigError) => logger.error(s"Invalid configuration: ${e.getMessage}").as(ExitCode.Error)
        case Left(e)              => logger.error(e)("API failed to start").as(ExitCode.Error)
      }
}
