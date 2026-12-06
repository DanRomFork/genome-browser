package genomebrowser.api

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*
import genomebrowser.db.DbConfig

final case class AppConfig(server: ServerConfig, db: DbConfig, auth: AuthConfig)

object AppConfig {
  def load[F[_]: Env: MonadThrow]: F[AppConfig] =
    (ServerConfig.load[F], DbConfig.load[F], AuthConfig.load[F]).mapN(AppConfig.apply)
}
