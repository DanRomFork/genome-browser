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

/** B5.1a: edit races on a throwaway committing database (dropped afterwards). */
class EditCommentConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("editconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private def edit(text: String, expected: Int): CommentEdit =
    CommentEdit.from(text, expected).fold(es => sys.error(es.toString), identity)

  private def reply(text: String): NewReply =
    NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).fold(e => sys.error(e.message), identity))

  private def thrown[A](rs: List[Either[Throwable, A]]): List[String] = rs.collect { case Left(t) => t.toString }

  private def openingId(xa: Transactor[IO], th: ThreadId): IO[CommentId] =
    sql"SELECT id FROM comment WHERE thread_id = ${th.value} ORDER BY seq LIMIT 1"
      .query[UUID]
      .unique
      .transact(xa)
      .map(CommentId(_))

  private def state(xa: Transactor[IO], id: CommentId): IO[(String, String, Int, Int)] =
    sql"""SELECT c.status, c.body, c.revision, (SELECT count(*) FROM comment_revision r WHERE r.comment_id = c.id)
          FROM comment c WHERE c.id = ${id.value}""".query[(String, String, Int, Int)].unique.transact(xa)

  test("parallel edits from one revision with different bodies: exactly one Edited, the rest Stale") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        rounds <- (1 to 10).toList.traverse { _ =>
          val th = newThread()
          for {
            _ <- e.comments.createThread(a._1.id, th)
            op <- openingId(xa, th.id)
            rs <- (1 to 8).toList
              .map(i => e.comments.editComment(a._1.id, op, edit(s"body $i", 1)).attempt)
              .parSequence
              .timeout(60.seconds)
            st <- state(xa, op)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rs, st) =>
          assertEquals(thrown(rs), Nil)
          val ok = rs.collect { case Right(x) => x }
          assertEquals(ok.count(_.isInstanceOf[EditCommentResult.Edited]), 1, ok.toString)
          assertEquals(ok.count(_ == EditCommentResult.Stale), 7, ok.toString)
          assertEquals((st._1, st._3, st._4), ("visible", 2, 1))
          assert(st._2.startsWith("body "), st.toString)
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("parallel identical edits from one revision: one Edited, the rest Unchanged, one history row") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        rounds <- (1 to 10).toList.traverse { _ =>
          val th = newThread()
          for {
            _ <- e.comments.createThread(a._1.id, th)
            op <- openingId(xa, th.id)
            rs <- List
              .fill(8)(e.comments.editComment(a._1.id, op, edit("same text", 1)).attempt)
              .parSequence
              .timeout(60.seconds)
            st <- state(xa, op)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rs, st) =>
          assertEquals(thrown(rs), Nil)
          val ok = rs.collect { case Right(x) => x }
          assertEquals(ok.count(_.isInstanceOf[EditCommentResult.Edited]), 1, ok.toString)
          assertEquals(ok.count(_.isInstanceOf[EditCommentResult.Unchanged]), 7, ok.toString)
          assertEquals(st, ("visible", "same text", 2, 1))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("a chain of parallel edit rounds keeps the history contiguous") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        th = newThread()
        _ <- e.comments.createThread(a._1.id, th)
        op <- openingId(xa, th.id)
        _ <- (1 to 15).toList.traverse_ { round =>
          List
            .tabulate(4)(i => e.comments.editComment(a._1.id, op, edit(s"r$round-$i", round)).attempt)
            .parSequence
            .timeout(60.seconds)
            .map(rs => assertEquals(thrown(rs), Nil))
        }
        st <- state(xa, op)
        inv <- e.invariants
      } yield {
        assertEquals((st._1, st._3, st._4), ("visible", 16, 15))
        assertEquals(inv, Nil)
      }
    }
  }

  test("an edit racing the moderation hide: no exception; Edited or Gone; invariants and history consistent") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        admin = CommentAdmin.database[IO](xa, c.now)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          val r = reply("bob")
          for {
            _ <- c.advance(java.time.Duration.ofHours(2)) // the 20-per-hour window
            _ <- e.comments.createThread(a._1.id, th)
            _ <- e.comments.reply(b._1.id, th.id, r)
            rs <- (
              e.comments.editComment(b._1.id, r.id, edit("bob, edited", 1)).attempt,
              admin.hide(r.id).attempt
            ).parTupled.timeout(60.seconds)
            st <- state(xa, r.id)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((ed, hide), st) =>
          assertEquals(thrown(List(ed)) ++ thrown(List(hide)), Nil)
          assert(hide.exists(_.isInstanceOf[HideCommentResult.Hidden]), hide.toString)
          ed match {
            case Right(_: EditCommentResult.Edited) => assertEquals(st, ("hidden", "bob, edited", 2, 1))
            case Right(EditCommentResult.Gone)      => assertEquals(st, ("hidden", "bob", 1, 0))
            case other                              => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("an edit racing the author's delete: Edited or Gone, delete always succeeds, invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread()
          val r = reply("bob")
          for {
            _ <- c.advance(java.time.Duration.ofHours(2)) // the 20-per-hour window
            _ <- e.comments.createThread(a._1.id, th)
            _ <- e.comments.reply(b._1.id, th.id, r)
            rs <- (
              e.comments.editComment(b._1.id, r.id, edit("bob, edited", 1)).attempt,
              e.comments.deleteComment(b._1.id, r.id).attempt
            ).parTupled.timeout(60.seconds)
            st <- state(xa, r.id)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((ed, del), st) =>
          assertEquals(thrown(List(ed)) ++ thrown(List(del)), Nil)
          assertEquals(del, Right(DeleteCommentResult.Deleted))
          ed match {
            case Right(_: EditCommentResult.Edited) => assertEquals(st, ("deleted", "bob, edited", 2, 1))
            case Right(EditCommentResult.Gone)      => assertEquals(st._1, "deleted"); assertEquals(st._3, 1)
            case other                              => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("an edit of the opening comment racing another user's reply: both succeed, preview and count right") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 25).toList.traverse { _ =>
          val th = newThread(body = "opening")
          for {
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, th)
            op <- openingId(xa, th.id)
            rs <- (
              e.comments.editComment(a._1.id, op, edit("opening, edited", 1)).attempt,
              e.comments.reply(b._1.id, th.id, reply("reply")).attempt
            ).parTupled.timeout(60.seconds)
            row <- sql"SELECT comment_count, preview FROM thread WHERE id = ${th.id.value}"
              .query[(Int, Option[String])]
              .unique
              .transact(xa)
          } yield (rs, row)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((ed, rep), row) =>
          assertEquals(thrown(List(ed)) ++ thrown(List(rep)), Nil)
          assert(ed.exists(_.isInstanceOf[EditCommentResult.Edited]), ed.toString)
          assert(rep.exists(_.isInstanceOf[ReplyResult.Created]), rep.toString)
          assertEquals(row, (2, Some("opening, edited")))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("an edit racing the author's deleteAccount: no deadlock; Edited or NotSignedIn; invariants hold") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        owner <- e.user("owner@example.org", "Owner")
        rounds <- (1 to 20).toList.traverse { i =>
          val th = newThread()
          val own = reply("mine")
          for {
            us <- e.user(s"race$i@example.org", s"Racer $i")
            (u, s) = us
            _ <- e.comments.createThread(owner._1.id, th)
            _ <- e.comments.reply(u.id, th.id, own)
            rs <- (
              e.comments.editComment(u.id, own.id, edit("mine, edited", 1)).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled.timeout(60.seconds)
            st <- state(xa, own.id)
          } yield (rs, st)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((ed, acc), st) =>
          assertEquals(thrown(List(ed)) ++ thrown(List(acc)), Nil)
          assertEquals(acc, Right(DeleteAccountResult.Deleted))
          ed match {
            case Right(_: EditCommentResult.Edited)   => assertEquals(st._3, 2)
            case Right(EditCommentResult.NotSignedIn) => assertEquals(st._3, 1)
            case other                                => fail(s"unexpected $other")
          }
          assertEquals(st._3 - 1, st._4)
        }
        assertEquals(inv, Nil)
      }
    }
  }
}
