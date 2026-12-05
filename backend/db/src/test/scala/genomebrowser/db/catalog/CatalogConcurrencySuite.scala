package genomebrowser.db.catalog

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.db.catalog.CatalogTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** Uses committing transactors on throwaway databases so nothing leaks into other suites. */
class CatalogConcurrencySuite extends CatsEffectSuite {
  import RegistrationResult.*

  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def freshDb: IO[DbConfig] = IO.blocking {
    val db = database()
    val name = "conc_" + UUID.randomUUID().toString.replace("-", "")
    val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
    finally admin.close()
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    DbConfig(url, db.username, db.password, 4)
  }

  private val migrated: cats.effect.Resource[IO, (DbConfig, Transactor[IO])] =
    for {
      cfg <- cats.effect.Resource.eval(freshDb)
      xa <- Database.transactor[IO](cfg)
      _ <- cats.effect.Resource.eval(Migrations.migrate[IO](xa.kernel))
    } yield (cfg, xa)

  test("two parallel registrations of the same new assembly: exactly one wins, no partial data") {
    // Valid outcomes per run: the loser either hit the unique index while the winner was in flight
    // (Conflict(ConcurrentRegistration)), or ran after the winner committed (AlreadyRegistered).
    // Registered twice, a different conflict, or an exception are all failures.
    val runs = 15
    migrated.use { case (_, xa) =>
      val reg = CatalogRegistrar.database[IO](xa)
      val one = (0 until runs).toList.traverse { i =>
        // Fresh accession and taxon per run so each run races on brand-new rows.
        val r = variant(
          accession = f"GCF_${100 + i}%09d.1",
          taxonId = 1000 + i,
          setId = "set-a",
          release = "R"
        )
        (reg.register(r), reg.register(r)).parTupled
      }
      for {
        outcomes <- one
        c <- counts(xa)
      } yield {
        outcomes.foreach { case (a, b) =>
          val rs = List(a, b)
          assertEquals(rs.count(_.isInstanceOf[Registered]), 1, rs.toString)
          assert(
            rs.contains(Conflict(RegistrationConflict.ConcurrentRegistration)) || rs.contains(AlreadyRegistered),
            rs.toString
          )
        }
        assertEquals(c, Counts(runs, runs, runs * 3, runs))
      }
    }
  }

  test("a unique violation from a concurrent in-flight organism insert maps to ConcurrentRegistration") {
    // Deterministic: an open raw transaction holds taxon 900000 uncommitted. The registrar does not see it,
    // tries to insert the same taxon, blocks on the unique index, and fails with 23505 once we commit.
    migrated.use { case (cfg, xa) =>
      val reg = CatalogRegistrar.database[IO](xa)
      val holder = cats.effect.Resource.make(IO.blocking {
        val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
        c.setAutoCommit(false)
        c
      })(c => IO.blocking(c.close()))
      val waiting =
        sql"SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()"
          .query[Int]
          .unique
          .transact(xa)
      holder.use { c =>
        for {
          _ <- IO.blocking(
            c.createStatement()
              .execute("INSERT INTO organism (scientific_name, taxon_id) VALUES ('Spikeus testensis', 900000)")
          )
          fiber <- reg.register(tiny).start
          // Bounded poll (max ~20s) until the registrar is blocked on our uncommitted row.
          _ <- (IO.sleep(50.millis) *> waiting).iterateUntil(_ >= 1).timeout(20.seconds)
          _ <- IO.blocking(c.commit())
          r <- fiber.joinWithNever
          cnt <- counts(xa)
        } yield {
          assertEquals(r, Conflict(RegistrationConflict.ConcurrentRegistration))
          assertEquals(cnt, Counts(1, 0, 0, 0))
        }
      }
    }
  }
}
