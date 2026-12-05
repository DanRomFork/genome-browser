package genomebrowser.db

import cats.effect.{IO, Resource}
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.util.concurrent.TimeoutException
import scala.concurrent.duration.*

class HealthCheckSuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  private def config: DbConfig = DbConfig(database().jdbcUrl, database().username, database().password, 2)

  test("check succeeds against a live database") {
    Database.transactor[IO](config).use(xa => HealthCheck.database[IO](xa).check)
  }

  // Deterministic timeout test: the transactor's connection acquisition never completes,
  // so only the timeout can end the check.
  test("check fails with TimeoutException when the database never responds") {
    Database.transactor[IO](config).use { xa =>
      val hanging = xa.copy(connect0 = _ => Resource.eval(IO.never))
      HealthCheck.database[IO](hanging, 100.millis).check.attempt.timeout(5.seconds).map {
        case Left(_: TimeoutException) => ()
        case other                     => fail(s"expected TimeoutException, got $other")
      }
    }
  }

  test("check fails for an unreachable database") {
    val xa = doobie.Transactor.fromDriverManager[IO](
      driver = "org.postgresql.Driver",
      url = "jdbc:postgresql://localhost:1/x?connectTimeout=2",
      user = "u",
      password = "p",
      logHandler = None
    )
    HealthCheck.database[IO](xa).check.attempt.timeout(15.seconds).map(r => assert(r.isLeft, r.toString))
  }
}
