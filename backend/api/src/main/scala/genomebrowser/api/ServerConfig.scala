package genomebrowser.api

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}

final case class ServerConfig(host: Host, port: Port)

object ServerConfig {
  def load[F[_]: Env: MonadThrow]: F[ServerConfig] =
    for {
      host <- read[F, Host]("HOST", "0.0.0.0")(Host.fromString)
      port <- read[F, Port]("PORT", "8080")(Port.fromString)
    } yield ServerConfig(host, port)

  private def read[F[_]: Env: MonadThrow, A](name: String, default: String)(parse: String => Option[A]): F[A] =
    Env[F].get(name).map(_.getOrElse(default)).flatMap { raw =>
      parse(raw).liftTo[F](new IllegalArgumentException(s"Invalid $name: '$raw'"))
    }
}
