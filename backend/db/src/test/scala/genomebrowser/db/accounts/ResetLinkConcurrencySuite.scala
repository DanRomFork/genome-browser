package genomebrowser.db.accounts

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.EmailAddress
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** Committing transactor on a throwaway database, dropped afterwards. */
class ResetLinkConcurrencySuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)
  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def adminConn[A](f: java.sql.Connection => A): IO[A] = IO.blocking {
    val db = database()
    val c = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try f(c)
    finally c.close()
  }

  private val migrated: Resource[IO, Transactor[IO]] =
    for {
      name <- Resource.make(IO {
        val n = "reset_" + UUID.randomUUID().toString.replace("-", "")
        n
      }) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 8))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
    } yield xa

  test("parallel createResetLink calls for one user leave exactly one unused reset: the last committed one") {
    migrated.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "ann@example.org")
        admin = AdminAccounts.database(xa, c.now)
        addr = EmailAddress.from("ann@example.org").fold(e => sys.error(e.message), identity)
        results <- List.fill(12)(admin.createResetLink(addr)).parSequence
        rows <- sql"SELECT token_hash, used_at IS NULL FROM password_reset"
          .query[(Array[Byte], Boolean)]
          .to[List]
          .transact(xa)
      } yield {
        val tokens = results.map {
          case ResetLinkResult.Issued(i) => i.token.value
          case other                     => fail(s"expected Issued, got $other")
        }
        assertEquals(tokens.distinct.size, 12)
        assertEquals(rows.size, 1)
        assert(rows.forall(_._2))
        val remaining = rows.head._1.map(b => f"${b & 0xff}%02x").mkString
        assert(tokens.map(sha256Hex).contains(remaining), "remaining hash matches none of the issued tokens")
      }
    }
  }

  test("repeated rounds of parallel calls never leave more than one unused reset") {
    migrated.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "ann@example.org")
        admin = AdminAccounts.database(xa, c.now)
        addr = EmailAddress.from("ann@example.org").fold(e => sys.error(e.message), identity)
        counts <- (1 to 5).toList.traverse { _ =>
          List.fill(6)(admin.createResetLink(addr)).parSequence *>
            sql"SELECT count(*) FROM password_reset WHERE used_at IS NULL".query[Int].unique.transact(xa)
        }
      } yield assertEquals(counts, List.fill(5)(1))
    }
  }
}
