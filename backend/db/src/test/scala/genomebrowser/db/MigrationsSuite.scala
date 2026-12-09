package genomebrowser.db

import cats.effect.IO
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}
import org.flywaydb.core.Flyway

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

  test("migrate on a fresh database applies 5 migrations and creates flyway_schema_history") {
    for {
      cfg <- freshDb
      n <- Database.transactor[IO](cfg).use(xa => Migrations.migrate[IO](xa.kernel))
      exists <- historyTableExists(cfg)
    } yield {
      assertEquals(n, 5)
      assert(exists)
    }
  }

  test("running migrate twice is idempotent") {
    for {
      cfg <- freshDb
      r <- Database
        .transactor[IO](cfg)
        .use(xa => Migrations.migrate[IO](xa.kernel).product(Migrations.migrate[IO](xa.kernel)))
    } yield assertEquals(r, (5, 0))
  }

  private def flyway(cfg: DbConfig, target: Option[String]): Flyway = {
    val c = Flyway.configure().dataSource(cfg.jdbcUrl, cfg.user, cfg.password).locations(Migrations.Location)
    target.fold(c)(t => c.target(t)).load()
  }

  private def sqlRows[A](cfg: DbConfig, sql: String)(read: java.sql.ResultSet => A): IO[List[A]] = IO.blocking {
    val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
    try {
      val rs = c.createStatement().executeQuery(sql)
      Iterator.continually(rs).takeWhile(_.next()).map(read).toList
    } finally c.close()
  }

  private def update(cfg: DbConfig, sql: String): IO[Unit] = IO.blocking {
    val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
    try c.createStatement().execute(sql): Unit
    finally c.close()
  }

  private val T = "timestamptz '2026-01-01 00:00:00+00'"
  private val Hash = "'$argon2id$v=19$m=16,t=1,p=1$c2FsdA$aGFzaA'"
  private def thread(id: Int, feature: String) =
    s"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview,
                            preview_author_id, feature_set_id, feature_id, feature_type, feature_label)
        SELECT '00000000-0000-0000-0000-00000000000$id', u.id, $T, $T, 'visible', 1, 'p', u.id, $feature
        FROM app_user u"""

  test("V5 clears feature contexts stored by V4, keeps the threads, renames the column and adds the part CHECK") {
    for {
      cfg <- freshDb
      _ <- IO.blocking(flyway(cfg, Some("4")).migrate())
      _ <- update(cfg, "INSERT INTO organism (scientific_name, taxon_id) VALUES ('Testus migratus', 987655)")
      _ <- update(
        cfg,
        "INSERT INTO assembly (organism_id, accession, name, source) SELECT id, 'GCF_900000001.1', 'one', 's' FROM organism"
      )
      _ <- update(
        cfg,
        "INSERT INTO annotation_set (assembly_id, slug, source, release, is_default) SELECT id, 'set1', 'src', 'r1', true FROM assembly"
      )
      _ <- update(
        cfg,
        s"""INSERT INTO app_user (email, display_name, password_hash, status, terms_version, terms_accepted_at, created_at)
            VALUES ('a@example.org', 'Ann', $Hash, 'active', 'v1', $T, $T)"""
      )
      _ <- update(cfg, thread(1, "(SELECT id FROM annotation_set), 'exon-1', 'mRNA', 'a client label'"))
      _ <- update(cfg, thread(2, "NULL, NULL, NULL, NULL"))
      applied <- IO.blocking(flyway(cfg, None).migrate().migrationsExecuted)
      after <- sqlRows(
        cfg,
        "SELECT id::text, feature_set_id, feature_id, feature_part, feature_label FROM thread ORDER BY id"
      )(rs =>
        (
          rs.getString(1),
          Option(rs.getString(2)),
          Option(rs.getString(3)),
          Option(rs.getString(4)),
          Option(rs.getString(5))
        )
      )
      oldColumn <- sqlRows(
        cfg,
        "SELECT column_name FROM information_schema.columns WHERE table_name = 'thread' AND column_name = 'feature_type'"
      )(_.getString(1))
      bad <- IO.blocking {
        val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
        try
          scala.util
            .Try(
              c.createStatement()
                .execute(
                  "UPDATE thread SET feature_set_id = (SELECT id FROM annotation_set), feature_id = 'x', feature_part = 'mRNA', feature_label = 'l'"
                )
            )
            .toEither
        finally c.close()
      }
    } yield {
      assertEquals(applied, 1)
      assertEquals(
        after,
        List(
          ("00000000-0000-0000-0000-000000000001", None, None, None, None),
          ("00000000-0000-0000-0000-000000000002", None, None, None, None)
        )
      )
      assertEquals(oldColumn, Nil)
      assert(bad.left.exists(_.getMessage.contains("thread_feature_part")), bad.toString)
    }
  }

  test("Location matches the testkit location") {
    assertEquals(Migrations.Location, TestDatabase.MigrationLocation)
  }
}
