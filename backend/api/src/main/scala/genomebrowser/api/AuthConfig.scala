package genomebrowser.api

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*
import genomebrowser.db.{ConfigError, EnvVars}

final case class AuthConfig(cookieSecure: Boolean, allowedOrigins: Set[String])

object AuthConfig {
  private val OriginPattern = "^https?://[a-z0-9.-]+(:[0-9]{1,5})?$".r

  def load[F[_]: Env: MonadThrow]: F[AuthConfig] =
    (
      EnvVars.optional[F, Boolean]("COOKIE_SECURE", "true")(_.toBooleanOption),
      Env[F].get("ALLOWED_ORIGINS").map(_.getOrElse("https://localhost")).flatMap(origins[F])
    ).mapN(AuthConfig.apply)

  private def origins[F[_]: MonadThrow](raw: String): F[Set[String]] = {
    val entries = raw.split(",", -1).map(_.trim).toList
    entries.find(!OriginPattern.matches(_)) match {
      case Some(bad) => MonadThrow[F].raiseError(new ConfigError(s"Invalid ALLOWED_ORIGINS entry: '$bad'"))
      case None      => entries.toSet.pure[F]
    }
  }
}
