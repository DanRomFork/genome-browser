package genomebrowser.cli

import cats.effect.IO
import cats.effect.std.Env
import doobie.Transactor
import genomebrowser.db.{Database, DbConfig, Migrations}

object CliDatabase {

  /** Loads DB config from the environment, migrates, and runs `f` with a small pool. */
  def use[A](f: Transactor[IO] => IO[A])(implicit env: Env[IO]): IO[A] =
    DbConfig.load[IO].flatMap { cfg =>
      Database.transactor[IO](cfg.copy(poolSize = 2)).use { xa =>
        Migrations.migrate[IO](xa.kernel) *> f(xa)
      }
    }
}
