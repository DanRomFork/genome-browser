package genomebrowser.db.accounts

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** B4.7: the browser-test seed. Uses throwaway committing databases because the seed needs an empty app_user. */
class E2eSeedSuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)
  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private def adminConn[A](f: java.sql.Connection => A): IO[A] = IO.blocking {
    val db = database()
    val c = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try f(c)
    finally c.close()
  }

  private val ready: Resource[IO, Transactor[IO]] =
    for {
      name <- Resource.make(IO("seed_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 8))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
    } yield xa

  private val users = List(email("alice@e2e.test") -> name("Alice (e2e)"), email("bob@e2e.test") -> name("Bob (e2e)"))
  private def name(s: String) = DisplayName.from(s).fold(e => sys.error(e.message), identity)

  private def seeder(xa: Transactor[IO], c: TestClock, h: PasswordHasher[IO]) = E2eSeed.database[IO](xa, h, c.now)

  test("seeds the users; passwords and sessions are stored hashed only; both log in") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        res <- seeder(xa, c, h).seed(users)
        seeded = res.getOrElse(fail("expected Some"))
        acc <- service(xa, c, h)
        sessions = SessionService.database[IO](xa, c.now)
        sessionRows <- sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)
        logins <- seeded.traverse(u => acc.logIn(u.email.value, u.password))
        auths <- seeded.traverse(u => sessions.authenticate(u.session))
        stored <- sql"SELECT email, display_name, password_hash FROM app_user ORDER BY id"
          .query[(String, String, Option[String])]
          .to[List]
          .transact(xa)
        everything <-
          sql"SELECT row_to_json(u)::text FROM app_user u UNION ALL SELECT row_to_json(s)::text FROM session s"
            .query[String]
            .to[List]
            .transact(xa)
      } yield {
        assertEquals(seeded.map(_.email.value), List("alice@e2e.test", "bob@e2e.test"))
        assertEquals(seeded.map(_.displayName.value), List("Alice (e2e)", "Bob (e2e)"))
        seeded.foreach { u =>
          assertEquals(u.password.length, 43)
          assertEquals(u.session.value.length, 43)
          assertNotEquals(u.password, u.session.value)
        }
        assertEquals(seeded.map(_.password).distinct.size, 2)
        assertEquals(stored.map(_._1), List("alice@e2e.test", "bob@e2e.test"))
        assert(stored.forall(_._3.exists(_.startsWith("$argon2"))), stored.toString)
        assertEquals(sessionRows, 2L)
        val blob = everything.mkString("\n")
        seeded.foreach { u =>
          assert(!blob.contains(u.password))
          assert(!blob.contains(u.session.value))
        }
        assert(logins.forall(_.isInstanceOf[LoginResult.LoggedIn]), logins.toString)
        assertEquals(auths.map(_.map(_.user.email.value)), List(Some("alice@e2e.test"), Some("bob@e2e.test")))
      }
    }
  }

  test("refuses with None and writes nothing when a user exists") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        acc <- service(xa, c, h)
        _ <- signUp(xa, c, acc, "real@example.org", "Real")
        r <- seeder(xa, c, h).seed(users)
        n <- sql"SELECT count(*) FROM app_user".query[Long].unique.transact(xa)
        s <- sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)
      } yield {
        assertEquals(r, None)
        assertEquals(n, 1L)
        assertEquals(s, 1L)
      }
    }
  }

  test("refuses when the only user is deleted") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        acc <- service(xa, c, h)
        us <- signUp(xa, c, acc, "gone@example.org", "Gone")
        _ <- acc.deleteAccount(AuthenticatedUser(us._1, us._2.hash), Pw)
        r <- seeder(xa, c, h).seed(users)
        n <- sql"SELECT count(*) FROM app_user".query[Long].unique.transact(xa)
      } yield {
        assertEquals(r, None)
        assertEquals(n, 1L)
      }
    }
  }

  test("a second seed is refused") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        s = seeder(xa, c, h)
        r1 <- s.seed(users)
        r2 <- s.seed(users)
        n <- sql"SELECT count(*) FROM app_user".query[Long].unique.transact(xa)
      } yield {
        assert(r1.isDefined)
        assertEquals(r2, None)
        assertEquals(n, 2L)
      }
    }
  }

  test("parallel seeds on an empty database: exactly one succeeds, two users exist") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        s = seeder(xa, c, h)
        rs <- List.fill(6)(s.seed(users).attempt).parSequence.timeout(60.seconds)
        n <- sql"SELECT count(*) FROM app_user".query[Long].unique.transact(xa)
      } yield {
        assertEquals(rs.collect { case Left(t) => t.toString }, Nil)
        assertEquals(rs.count(_.exists(_.isDefined)), 1)
        assertEquals(rs.count(_ == Right(None)), 5)
        assertEquals(n, 2L)
      }
    }
  }
}
