package genomebrowser.db.comments

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** The new-comment limit under parallel posts by one user, on a throwaway committing database. */
class RateLimitConcurrencySuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)
  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private def adminConn[A](f: java.sql.Connection => A): IO[A] = IO.blocking {
    val db = database()
    val c = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
    try f(c)
    finally c.close()
  }

  private val ready: Resource[IO, Transactor[IO]] =
    for {
      name <- Resource.make(IO("ratelim_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private type R = Either[CreateThreadResult, ReplyResult]

  private def reply(): NewReply =
    NewReply(CommentId(UUID.randomUUID()), CommentBody.from("racing").fold(e => sys.error(e.message), identity))

  private def inWindow(e: Env, userId: Long): IO[Long] =
    e.n(s"SELECT count(*) FROM comment WHERE author_id = $userId")

  test("30 parallel new comments (threads and replies) with 15 in the window: exactly 5 succeed, none above 20") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        seedThreads = List.fill(15)(newThread())
        _ <- seedThreads.traverse_(t => e.comments.createThread(a._1.id, t))
        target = newThread()
        _ <- e.comments.createThread(b._1.id, target) // Bob's thread: Ann replies to it below
        jobs = (1 to 30).toList.map { i =>
          if (i % 2 == 0) e.comments.createThread(a._1.id, newThread()).attempt.map(_.map(x => (Left(x): R)))
          else e.comments.reply(a._1.id, target.id, reply()).attempt.map(_.map(x => (Right(x): R)))
        }
        rs <- jobs.parSequence.timeout(2.minutes)
        total <- inWindow(e, a._1.id.value)
        bobs <- inWindow(e, b._1.id.value)
        inv <- e.invariants
      } yield {
        assertEquals(rs.collect { case Left(t) => t.toString }, Nil)
        val ok = rs.collect { case Right(x) => x }
        val created = ok.count {
          case Left(_: CreateThreadResult.Created) | Right(_: ReplyResult.Created) => true
          case _                                                                   => false
        }
        val limited = ok.count {
          case Left(_: CreateThreadResult.RateLimited) | Right(_: ReplyResult.RateLimited) => true
          case _                                                                           => false
        }
        assertEquals(created, 5, ok.toString)
        assertEquals(limited, 25, ok.toString)
        assertEquals(total, 20L)
        assertEquals(bobs, 1L)
        assertEquals(inv, Nil)
      }
    }
  }

  test("25 parallel creates by one user from nothing: exactly 20 Created and 5 RateLimited") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        rs <- List
          .fill(25)(())
          .map(_ => e.comments.createThread(a._1.id, newThread()).attempt)
          .parSequence
          .timeout(2.minutes)
        total <- inWindow(e, a._1.id.value)
      } yield {
        assertEquals(rs.collect { case Left(t) => t.toString }, Nil)
        val ok = rs.collect { case Right(x) => x }
        assertEquals(ok.count(_.isInstanceOf[CreateThreadResult.Created]), 20, ok.toString)
        assertEquals(ok.count(_.isInstanceOf[CreateThreadResult.RateLimited]), 5, ok.toString)
        assertEquals(total, 20L)
      }
    }
  }

  test("two users in parallel, each over the limit: each gets exactly 20") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        jobs = (1 to 50).toList.map(i =>
          e.comments.createThread(if (i % 2 == 0) a._1.id else b._1.id, newThread()).attempt
        )
        rs <- jobs.parSequence.timeout(2.minutes)
        ta <- inWindow(e, a._1.id.value)
        tb <- inWindow(e, b._1.id.value)
      } yield {
        assertEquals(rs.collect { case Left(t) => t.toString }, Nil)
        assertEquals((ta, tb), (20L, 20L))
      }
    }
  }
}
