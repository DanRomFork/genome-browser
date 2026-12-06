package genomebrowser.db.comments

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** B4.7: moderation hide racing user operations, on a throwaway committing database. */
class CommentAdminConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("hideconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private def reply(text: String): NewReply =
    NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).fold(e => sys.error(e.message), identity))

  private def thrown[A](rs: List[Either[Throwable, A]]): List[String] = rs.collect { case Left(t) => t.toString }

  private def opening(xa: Transactor[IO], th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(xa)
      .map(CommentId(_))

  private def status(xa: Transactor[IO], th: ThreadId) =
    sql"SELECT status, comment_count FROM thread WHERE id = ${th.value}".query[(String, Int)].unique.transact(xa)

  test("hide of the only comment racing a reply: no deadlock, invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        admin = CommentAdmin.database[IO](xa, c.now)
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          for {
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            first <- opening(xa, th.id)
            rs <- (admin.hide(first).attempt, e.comments.reply(b._1.id, th.id, reply("racing")).attempt).parTupled
              .timeout(60.seconds)
            st <- status(xa, th.id)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((h, r), st) =>
          assertEquals(thrown(List(h, r)), Nil)
          assert(h.exists(_.isInstanceOf[HideCommentResult.Hidden]), h.toString)
          r match {
            case Right(_: ReplyResult.Created) => assertEquals(st, ("visible", 1))
            case Right(ReplyResult.ThreadGone) => assertEquals(st, ("hidden", 0))
            case other                         => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("hide racing the author's deleteComment of the same comment: one wins, no deadlock") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        admin = CommentAdmin.database[IO](xa, c.now)
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          for {
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            first <- opening(xa, th.id)
            rs <- (admin.hide(first).attempt, e.comments.deleteComment(a._1.id, first).attempt).parTupled
              .timeout(60.seconds)
            st <- status(xa, th.id)
            cs <- sql"SELECT status FROM comment WHERE id = ${first.value}".query[String].unique.transact(xa)
          } yield (rs, st, cs)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((h, d), st, cs) =>
          assertEquals(thrown(List(h, d)), Nil)
          assert(d == Right(DeleteCommentResult.Deleted) || d == Right(DeleteCommentResult.NotFound), d.toString)
          h match {
            case Right(HideCommentResult.Hidden(_)) =>
              // hide won; the delete then either followed it (deleted) or lost nothing
              assert(cs == "hidden" || cs == "deleted", cs)
            case Right(HideCommentResult.IsDeleted) => assertEquals((cs, st._1), ("deleted", "deleted"))
            case other                              => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("hide racing createThread replay of the same thread: no deadlock, invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        admin = CommentAdmin.database[IO](xa, c.now)
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          for {
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            first <- opening(xa, th.id)
            rs <- (admin.hide(first).attempt, e.comments.createThread(a._1.id, th).attempt).parTupled
              .timeout(60.seconds)
          } yield rs
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (h, r) =>
          assertEquals(thrown(List(h, r)), Nil)
          assert(h.exists(_.isInstanceOf[HideCommentResult.Hidden]), h.toString)
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("hide racing the author's deleteAccount: no deadlock, invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        admin = CommentAdmin.database[IO](xa, c.now)
        rounds <- (1 to 20).toList.traverse { i =>
          val th = newThread()
          for {
            us <- e.user(s"race$i@example.org", s"Racer $i")
            (u, s) = us
            _ <- e.comments.createThread(u.id, th)
            first <- opening(xa, th.id)
            rs <- (
              admin.hide(first).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled
              .timeout(60.seconds)
          } yield rs
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (h, d) =>
          assertEquals(thrown(List(h, d)), Nil)
          assertEquals(d, Right(DeleteAccountResult.Deleted))
          assert(h.exists(_.isInstanceOf[HideCommentResult.Hidden]), h.toString)
        }
        assertEquals(inv, Nil)
      }
    }
  }
}
