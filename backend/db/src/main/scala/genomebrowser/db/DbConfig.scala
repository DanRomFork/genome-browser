package genomebrowser.db

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*

final case class DbConfig(jdbcUrl: String, user: String, password: String, poolSize: Int) {
  // A JDBC URL may carry credentials in its query string.
  def safeUrl: String = jdbcUrl.takeWhile(_ != '?')

  override def toString: String = s"DbConfig(jdbcUrl=$safeUrl, user=$user, password=***, poolSize=$poolSize)"
}

object DbConfig {
  private val UrlPrefix = "jdbc:postgresql://"

  def load[F[_]: Env: MonadThrow]: F[DbConfig] =
    (
      EnvVars.optional[F, String]("DB_URL", UrlPrefix + "localhost:5432/genome_browser", s"must start with $UrlPrefix")(
        u => Some(u).filter(_.startsWith(UrlPrefix))
      ),
      EnvVars.optional[F, String]("DB_USER", "genome_browser")(u => Some(u).filter(_.nonEmpty)),
      EnvVars.required[F, String]("DB_PASSWORD")(Some(_)),
      EnvVars.optional[F, Int]("DB_POOL_SIZE", "10")(_.toIntOption.filter(n => n >= 2 && n <= 50))
    ).mapN(DbConfig.apply)
}
