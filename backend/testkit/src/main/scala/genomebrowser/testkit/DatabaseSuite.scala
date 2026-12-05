package genomebrowser.testkit

import cats.effect.IO
import doobie.Transactor
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite, Location, TestOptions}

trait DatabaseSuite extends CatsEffectSuite {
  val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  def dbTest(name: TestOptions)(body: Transactor[IO] => IO[Any])(implicit loc: Location): Unit =
    test(name)(database().rollback(body))
}
