package genomebrowser.db

import cats.effect.{Async, Resource, Sync}
import com.zaxxer.hikari.{HikariConfig, HikariDataSource}
import doobie.hikari.HikariTransactor
import doobie.util.transactor.Transactor

object Database {
  def transactor[F[_]: Async](config: DbConfig): Resource[F, Transactor.Aux[F, HikariDataSource]] =
    Resource
      .eval(Sync[F].delay {
        val hc = new HikariConfig()
        hc.setJdbcUrl(config.jdbcUrl)
        hc.setUsername(config.user)
        hc.setPassword(config.password)
        hc.setMaximumPoolSize(config.poolSize)
        hc.setPoolName("genome-browser")
        hc.setConnectionTimeout(5000L)
        hc
      })
      .flatMap(hc => HikariTransactor.fromHikariConfig[F](hc))
}
