package genomebrowser.db

import cats.effect.IO
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID

class MigrationsSuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  private def freshDb: IO[DbConfig] = IO.blocking {
    val db = database()
    val name = "migr_" + UUID.randomUUID().toString.replace("-", "")
    val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
    finally admin.close()
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    DbConfig(url, db.username, db.password, 2)
  }

  private def historyTableExists(cfg: DbConfig): IO[Boolean] = IO.blocking {
    val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
    try {
      val rs = c.createStatement().executeQuery("select to_regclass('public.flyway_schema_history') is not null")
      rs.next()
      rs.getBoolean(1)
    } finally c.close()
  }

  test("migrate on a fresh database applies 2 migrations and creates flyway_schema_history") {
    for {
      cfg <- freshDb
      n <- Database.transactor[IO](cfg).use(xa => Migrations.migrate[IO](xa.kernel))
      exists <- historyTableExists(cfg)
    } yield {
      assertEquals(n, 2)
      assert(exists)
    }
  }

  test("running migrate twice is idempotent") {
    for {
      cfg <- freshDb
      r <- Database
        .transactor[IO](cfg)
        .use(xa => Migrations.migrate[IO](xa.kernel).product(Migrations.migrate[IO](xa.kernel)))
    } yield assertEquals(r, (2, 0))
  }

  test("Location matches the testkit location") {
    assertEquals(Migrations.Location, TestDatabase.MigrationLocation)
  }
}
