package genomebrowser.api

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import genomebrowser.db.EnvVars

final case class ServerConfig(host: Host, port: Port)

object ServerConfig {
  def load[F[_]: Env: MonadThrow]: F[ServerConfig] =
    for {
      host <- EnvVars.optional[F, Host]("HOST", "0.0.0.0")(Host.fromString)
      port <- EnvVars.optional[F, Port]("PORT", "8080")(Port.fromString)
    } yield ServerConfig(host, port)
}
