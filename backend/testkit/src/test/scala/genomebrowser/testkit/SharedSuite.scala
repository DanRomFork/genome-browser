package genomebrowser.testkit

import cats.effect.IO
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

class SharedSuite extends CatsEffectSuite {
  // Started in beforeAll, outside munit's per-test timeout, so a cold image pull cannot fail the test.
  private val first: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("first", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ first

  test("shared resource returns the same instance every time") {
    TestDatabase.shared.use(IO.pure).map(again => assert(first() eq again))
  }
}
