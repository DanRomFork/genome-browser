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

/** Reply and delete races on a throwaway committing database (dropped afterwards). */
class ReplyDeleteConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("rdconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private def reply(text: String, id: UUID = UUID.randomUUID()): NewReply =
    NewReply(CommentId(id), CommentBody.from(text).fold(e => sys.error(e.message), identity))

  private def thrown[A](rs: List[Either[Throwable, A]]): List[String] = rs.collect { case Left(t) => t.toString }

  private def openingId(xa: Transactor[IO], th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(xa)
      .map(CommentId(_))

  private def threadStatus(xa: Transactor[IO], th: ThreadId): IO[(String, Int)] =
    sql"SELECT status, comment_count FROM thread WHERE id = ${th.value}".query[(String, Int)].unique.transact(xa)

  test("parallel identical replies by one user: one Created, the rest Replayed, one row, count +1") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        rounds <- (1 to 10).toList.traverse { _ =>
          val th = newThread()
          val r = reply("same")
          for {
            // Each round starts after the previous one left the 20-per-hour window.
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            rs <- List.fill(8)(e.comments.reply(a._1.id, th.id, r).attempt).parSequence.timeout(60.seconds)
            st <- threadStatus(xa, th.id)
            n <- e.n(s"SELECT count(*) FROM comment WHERE id = '${r.id.value}'")
          } yield (rs, st, n)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rs, st, n) =>
          assertEquals(thrown(rs), Nil)
          val ok = rs.collect { case Right(x) => x }
          assertEquals(ok.count(_.isInstanceOf[ReplyResult.Created]), 1, ok.toString)
          assertEquals(ok.count(_.isInstanceOf[ReplyResult.Replayed]), 7, ok.toString)
          assertEquals(n, 1L)
          assertEquals(st, ("visible", 2))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("two users racing one comment id: one Created, one Conflict, one row") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 20).toList.traverse { _ =>
          val th = newThread()
          val r = reply("same")
          for {
            // Each round starts after the previous one left the 20-per-hour window.
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            rs <- (e.comments.reply(a._1.id, th.id, r).attempt, e.comments.reply(b._1.id, th.id, r).attempt).parTupled
              .timeout(60.seconds)
            n <- e.n(s"SELECT count(*) FROM comment WHERE id = '${r.id.value}'")
          } yield (List(rs._1, rs._2), n)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rs, n) =>
          assertEquals(thrown(rs), Nil)
          val ok = rs.collect { case Right(x) => x }
          assertEquals(ok.count(_.isInstanceOf[ReplyResult.Created]), 1, ok.toString)
          assertEquals(ok.count(_ == ReplyResult.Conflict), 1, ok.toString)
          assertEquals(n, 1L)
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("parallel replies with distinct ids from several users: all Created, count correct") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        th = newThread()
        _ <- e.comments.createThread(a._1.id, th)
        rs <- (1 to 24).toList
          .map(i => e.comments.reply(if (i % 2 == 0) a._1.id else b._1.id, th.id, reply(s"r$i")).attempt)
          .parSequence
          .timeout(60.seconds)
        st <- threadStatus(xa, th.id)
        inv <- e.invariants
      } yield {
        assertEquals(thrown(rs), Nil)
        assertEquals(rs.collect { case Right(x) => x }.count(_.isInstanceOf[ReplyResult.Created]), 24)
        assertEquals(st, ("visible", 25))
        assertEquals(inv, Nil)
      }
    }
  }

  test("delete of the last visible comment racing a reply: ThreadGone or both succeed; never an exception") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          for {
            // Each round starts after the previous one left the 20-per-hour window.
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            opening <- openingId(xa, th.id)
            rs <- (
              e.comments.deleteComment(a._1.id, opening).attempt,
              e.comments.reply(b._1.id, th.id, reply("racing")).attempt
            ).parTupled.timeout(60.seconds)
            st <- threadStatus(xa, th.id)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((del, rep), st) =>
          assertEquals(thrown(List(del, rep)), Nil)
          assertEquals(del, Right(DeleteCommentResult.Deleted))
          rep match {
            case Right(_: ReplyResult.Created) => assertEquals(st, ("visible", 1))
            case Right(ReplyResult.ThreadGone) => assertEquals(st, ("deleted", 0))
            case other                         => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("two deletes of the last two visible comments at once: both Deleted, thread deleted, invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          val r = reply("second")
          for {
            // Each round starts after the previous one left the 20-per-hour window.
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            _ <- e.comments.reply(b._1.id, th.id, r)
            opening <- openingId(xa, th.id)
            rs <- (
              e.comments.deleteComment(a._1.id, opening).attempt,
              e.comments.deleteComment(b._1.id, r.id).attempt
            ).parTupled
              .timeout(60.seconds)
            st <- threadStatus(xa, th.id)
            vis <- sql"SELECT thread_visible FROM anchor_version WHERE thread_id = ${th.id.value}"
              .query[Boolean]
              .to[List]
              .transact(xa)
          } yield (rs, st, vis)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((x, y), st, vis) =>
          assertEquals(thrown(List(x, y)), Nil)
          assertEquals((x, y), (Right(DeleteCommentResult.Deleted), Right(DeleteCommentResult.Deleted)))
          assertEquals(st, ("deleted", 0))
          assertEquals(vis, List(false))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("two deletes of the same comment at once: Deleted twice, count consistent") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        th = newThread()
        _ <- e.comments.createThread(a._1.id, th)
        r = reply("x")
        _ <- e.comments.reply(b._1.id, th.id, r)
        rs <- List.fill(6)(e.comments.deleteComment(b._1.id, r.id).attempt).parSequence.timeout(60.seconds)
        st <- threadStatus(xa, th.id)
        inv <- e.invariants
      } yield {
        assertEquals(thrown(rs), Nil)
        assertEquals(rs.distinct, List(Right(DeleteCommentResult.Deleted)))
        assertEquals(st, ("visible", 1))
        assertEquals(inv, Nil)
      }
    }
  }

  test("a reply racing the author's deleteAccount, and a delete racing deleteAccount: no deadlock") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        owner <- e.user("owner@example.org", "Owner")
        rounds <- (1 to 20).toList.traverse { i =>
          val th = newThread()
          for {
            us <- e.user(s"race$i@example.org", s"Racer $i")
            (u, s) = us
            _ <- e.comments.createThread(owner._1.id, th)
            own = reply("mine")
            _ <- e.comments.reply(u.id, th.id, own)
            rs <- (
              e.comments.reply(u.id, th.id, reply("racing")).attempt,
              e.comments.deleteComment(u.id, own.id).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled.timeout(60.seconds)
          } yield rs
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rep, del, acc) =>
          assertEquals(thrown(List(rep, del, acc)), Nil)
          assertEquals(acc, Right(DeleteAccountResult.Deleted))
          assert(
            rep == Right(ReplyResult.NotSignedIn) || rep.exists(_.isInstanceOf[ReplyResult.Created]),
            rep.toString
          )
          assert(
            List(DeleteCommentResult.Deleted, DeleteCommentResult.NotSignedIn).map(Right(_)).contains(del),
            del.toString
          )
        }
        assertEquals(inv, Nil)
      }
    }
  }
}
