package genomebrowser.db.accounts

import cats.effect.{Deferred, IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.{EmailAddress, NewPassword, Password, PasswordHash, PasswordHasher}
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.{Connection, DriverManager}
import java.time.Duration
import java.util.UUID
import scala.concurrent.duration.*

/** The login limit under real concurrency; committing transactors on throwaway databases. */
class LoginThrottleConcurrencySuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def freshDb: IO[DbConfig] = IO.blocking {
    val db = database()
    val name = "thr_" + UUID.randomUUID().toString.replace("-", "")
    val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
    finally admin.close()
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    DbConfig(url, db.username, db.password, 16)
  }

  private val migrated: Resource[IO, (DbConfig, Transactor[IO])] =
    for {
      cfg <- Resource.eval(freshDb)
      xa <- Database.transactor[IO](cfg)
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
    } yield (cfg, xa)

  private val Bad = "wrong password here"

  private def ch(code: Int): String = Character.toString(code)

  private def rows(xa: Transactor[IO], key: String): IO[Long] =
    sql"SELECT count(*) FROM login_failure WHERE email_key = $key".query[Long].unique.transact(xa)

  /** An open raw transaction holding the advisory lock for the key, like a login in flight. */
  private def holding(cfg: DbConfig, key: String): Resource[IO, Connection] =
    Resource.make(IO.blocking {
      val c = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
      c.setAutoCommit(false)
      val st = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")
      st.setString(1, key)
      st.execute(): Unit
      c
    })(c => IO.blocking(c.close()))

  test("10 parallel wrong logins for one email: exactly 5 InvalidCredentials, 5 RateLimited, 5 rows") {
    migrated.use { case (_, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        runs <- (0 until 5).toList.traverse { i =>
          val addr = s"user$i@example.org"
          signUp(xa, c, svc, addr, "User") *>
            List.fill(10)(()).parTraverse(_ => svc.logIn(addr, Bad)).flatMap(rs => rows(xa, addr).map((rs, _)))
        }
      } yield runs.foreach { case (rs, n) =>
        assertEquals(rs.count(_ == LoginResult.InvalidCredentials), 5, rs.toString)
        assertEquals(rs.count(_.isInstanceOf[LoginResult.RateLimited]), 5, rs.toString)
        assertEquals(rs.collect { case LoginResult.RateLimited(s) => s }.distinct, List(900L))
        assertEquals(n, 5L)
      }
    }
  }

  test("parallel wrong logins never exceed five recorded failures") {
    migrated.use { case (_, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "ann@example.org")
        rs <- List.fill(12)(()).parTraverse(_ => svc.logIn("ann@example.org", Bad))
        n <- rows(xa, "ann@example.org")
        blocked <- svc.logIn("ann@example.org", Pw)
      } yield {
        assertEquals(rs.count(_ == LoginResult.InvalidCredentials), 5)
        assertEquals(n, 5L)
        assert(blocked.isInstanceOf[LoginResult.RateLimited], blocked.toString)
      }
    }
  }

  test("parallel attempts on different emails do not block each other") {
    migrated.use { case (_, xa) =>
      val users = (0 until 6).map(i => s"u$i@example.org").toList
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- users.traverse_(u => signUp(xa, c, svc, u, "User"))
        rs <- users.flatMap(u => List.fill(4)(u)).parTraverse(u => svc.logIn(u, Bad).tupleLeft(u))
        counts <- users.traverse(rows(xa, _))
      } yield {
        assert(rs.forall(_._2 == LoginResult.InvalidCredentials), rs.toString)
        assertEquals(counts, List.fill(6)(4L))
      }
    }
  }

  test("a login in flight for one key does not delay another key; the same key waits for the lock") {
    migrated.use { case (cfg, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "a@example.org", "A")
        _ <- signUp(xa, c, svc, "b@example.org", "B")
        res <- holding(cfg, "a@example.org").use { conn =>
          for {
            other <- svc.logIn("b@example.org", Pw).timeout(20.seconds)
            same <- svc.logIn("a@example.org", Bad).start
            _ <- IO.sleep(700.millis)
            stillWaiting <- same.join.timeout(10.millis).attempt.map(_.isLeft)
            _ <- IO.blocking(conn.commit())
            released <- same.joinWithNever.timeout(20.seconds)
          } yield (other, stillWaiting, released)
        }
      } yield {
        assert(res._1.isInstanceOf[LoginResult.LoggedIn], res._1.toString)
        assert(res._2, "the same key must wait for the advisory lock")
        assertEquals(res._3, LoginResult.InvalidCredentials)
      }
    }
  }

  test("empty, whitespace, over-long emails and over-long passwords never take the advisory lock") {
    // Hold the lock for every key those inputs could hash to (including the empty string); none may block.
    val long321 = "x" * 309 + "@example.org"
    migrated.use { case (cfg, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "a@example.org", "A")
        res <- List("", " ", long321, "a@example.org")
          .foldLeft(Resource.pure[IO, Unit](())) { (acc, key) =>
            acc *> holding(cfg, key).void
          }
          .use { _ =>
            List(
              svc.logIn("", Pw),
              svc.logIn("   ", Pw),
              svc.logIn(long321, Pw),
              svc.logIn("  " + long321, Pw),
              svc.logIn("a@example.org", "p" * 2000)
            ).traverse(_.timeout(20.seconds))
          }
        n <- sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
      } yield {
        assertEquals(res, List.fill(5)(LoginResult.InvalidCredentials))
        assertEquals(n, 0L)
      }
    }
  }

  private val unstorable = List(
    "a" + ch(0) + "b@example.org",
    ch(0),
    "a" + ch(1) + "b@example.org",
    "a" + ch(0x7f) + "b@example.org",
    "jos" + ch(0xe9) + "@example.org",
    ch(0x4f60) + "@example.org"
  )

  test("emails that cannot be stored (NUL, control, non-ASCII) are InvalidCredentials, take no lock, leave no rows") {
    migrated.use { case (cfg, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "a@example.org", "A")
        // Lock the keys that can be sent to PostgreSQL at all (NUL cannot be).
        keys = unstorable.map(EmailAddress.key).filterNot(_.contains(ch(0)))
        res <- keys
          .foldLeft(Resource.pure[IO, Unit](())) { (acc, key) => acc *> holding(cfg, key).void }
          .use(_ => unstorable.flatTraverse(m => List.fill(6)(m).traverse(svc.logIn(_, Pw).timeout(20.seconds))))
        n <- sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
      } yield {
        assertEquals(res, List.fill(unstorable.size * 6)(LoginResult.InvalidCredentials))
        assertEquals(n, 0L)
      }
    }
  }

  test("pruning never waits for a row another transaction has locked, and that row survives") {
    migrated.use { case (cfg, xa) =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "a@example.org", "A")
        old = t0.minus(Duration.ofHours(3))
        _ <- sql"INSERT INTO login_failure (email_key, attempted_at) VALUES ('b@example.org', $old)".update.run
          .transact(xa)
        res <- Resource
          .make(IO.blocking {
            val conn = DriverManager.getConnection(cfg.jdbcUrl, cfg.user, cfg.password)
            conn.setAutoCommit(false)
            conn
              .createStatement()
              .execute("SELECT * FROM login_failure WHERE email_key = 'b@example.org' FOR UPDATE"): Unit
            conn
          })(conn => IO.blocking(conn.close()))
          .use { conn =>
            for {
              wrong <- svc.logIn("a@example.org", Bad).timeout(20.seconds)
              ok <- svc.logIn("a@example.org", Pw).timeout(20.seconds)
              during <- rows(xa, "b@example.org")
              _ <- IO.blocking(conn.commit())
            } yield (wrong, ok, during)
          }
        _ <- svc.logIn("a@example.org", Bad) // a later login prunes the now unlocked expired row
        after <- rows(xa, "b@example.org")
      } yield {
        assertEquals(res._1, LoginResult.InvalidCredentials)
        assert(res._2.isInstanceOf[LoginResult.LoggedIn], res._2.toString)
        assertEquals(res._3, 1L, "the locked expired row survives the prune")
        assertEquals(after, 0L, "pruned once it is unlocked")
      }
    }
  }

  test("the success-path clear takes the key's advisory lock and waits while another transaction holds it") {
    migrated.use { case (cfg, xa) =>
      for {
        c <- clock()
        base <- hasher()
        inVerify <- Deferred[IO, Unit]
        release <- Deferred[IO, Unit]
        gated = new PasswordHasher[IO] {
          def hash(p: NewPassword) = base.hash(p)
          def verify(p: Password, hh: PasswordHash) = inVerify.complete(()) *> release.get *> base.verify(p, hh)
          def needsRehash(hh: PasswordHash) = base.needsRehash(hh)
        }
        plain <- service(xa, c, base)
        _ <- signUp(xa, c, plain, "a@example.org", "A")
        _ <- plain.logIn("a@example.org", Bad)
        svc <- service(xa, c, gated)
        fiber <- svc.logIn("a@example.org", Pw).start
        _ <- inVerify.get.timeout(20.seconds) // recordAttempt has committed; the login is hashing
        outcome <- holding(cfg, "a@example.org").use { conn =>
          for {
            _ <- release.complete(())
            _ <- IO.sleep(700.millis)
            waiting <- fiber.join.timeout(10.millis).attempt.map(_.isLeft)
            duringRows <- rows(xa, "a@example.org")
            _ <- IO.blocking(conn.commit())
          } yield (waiting, duringRows)
        }
        r <- fiber.joinWithNever.timeout(20.seconds)
        after <- rows(xa, "a@example.org")
      } yield {
        assert(outcome._1, "the clear must wait for the advisory lock")
        assertEquals(outcome._2, 2L, "failures are still there while the clear waits")
        assert(r.isInstanceOf[LoginResult.LoggedIn], r.toString)
        assertEquals(after, 0L)
      }
    }
  }
}
