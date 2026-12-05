package genomebrowser.db

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*

import scala.util.control.NoStackTrace

final class ConfigError(message: String) extends IllegalArgumentException(message) with NoStackTrace

private[genomebrowser] object EnvVars {
  def optional[F[_]: Env: MonadThrow, A](name: String, default: String, hint: String = "")(
      parse: String => Option[A]
  ): F[A] =
    Env[F].get(name).map(_.getOrElse(default)).flatMap { raw =>
      // A non-empty hint replaces the raw value in the message, for values that may hold credentials.
      val detail = if (hint.isEmpty) s": '$raw'" else s": $hint"
      parse(raw).liftTo[F](new ConfigError(s"Invalid $name$detail"))
    }

  // The raw value is never echoed: required variables may be secrets.
  def required[F[_]: Env: MonadThrow, A](name: String)(parse: String => Option[A]): F[A] =
    Env[F].get(name).flatMap {
      case Some(raw) if raw.nonEmpty => parse(raw).liftTo[F](new ConfigError(s"Invalid $name"))
      case _                         => MonadThrow[F].raiseError[A](new ConfigError(s"Missing $name"))
    }
}
