package genomebrowser.db

import cats.effect.Async
import cats.effect.syntax.all.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*

import scala.concurrent.duration.*

trait HealthCheck[F[_]] {
  def check: F[Unit]
}

object HealthCheck {
  def database[F[_]: Async](xa: Transactor[F], timeout: FiniteDuration = 2.seconds): HealthCheck[F] =
    new HealthCheck[F] {
      override def check: F[Unit] =
        sql"select 1".query[Int].unique.transact(xa).void.timeout(timeout)
    }
}
