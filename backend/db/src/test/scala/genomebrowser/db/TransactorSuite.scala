package genomebrowser.db

import cats.effect.IO
import doobie.syntax.all.*
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import scala.concurrent.duration.*

class TransactorSuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  private def config(poolSize: Int): DbConfig =
    DbConfig(database().jdbcUrl, database().username, database().password, poolSize)

  test("select 1 works and the pool size follows the config") {
    Database.transactor[IO](config(3)).use { xa =>
      sql"select 1".query[Int].unique.transact(xa).map { n =>
        assertEquals(n, 1)
        assertEquals(xa.kernel.getMaximumPoolSize, 3)
      }
    }
  }

  test("unreachable database fails acquisition within 15 seconds") {
    val bad = DbConfig("jdbc:postgresql://localhost:1/x", "u", "p", 2)
    Database.transactor[IO](bad).use_.attempt.timeout(15.seconds).map(r => assert(r.isLeft, r.toString))
  }

  test("wrong password fails acquisition with an authentication error") {
    Database
      .transactor[IO](config(2).copy(password = "definitely-wrong"))
      .use_
      .attempt
      .timeout(15.seconds)
      .map {
        case Left(e)  => assertAuthFailure(e)
        case Right(_) => fail("expected acquisition to fail")
      }
  }

  private def assertAuthFailure(e: Throwable): Unit = {
    val chain =
      Iterator.iterate(Option[Throwable](e))(_.flatMap(t => Option(t.getCause))).takeWhile(_.isDefined).flatten.toList
    assert(!e.isInstanceOf[java.util.concurrent.TimeoutException], e.toString)
    assert(
      chain.exists(t =>
        t.isInstanceOf[org.postgresql.util.PSQLException] || t
          .isInstanceOf[com.zaxxer.hikari.pool.HikariPool.PoolInitializationException]
      ),
      chain.toString
    )
    assert(
      chain.exists(t =>
        Option(t.getMessage).exists(m => m.toLowerCase.contains("authentication") || m.contains("28P01"))
      ),
      chain.map(_.getMessage).toString
    )
  }
}
