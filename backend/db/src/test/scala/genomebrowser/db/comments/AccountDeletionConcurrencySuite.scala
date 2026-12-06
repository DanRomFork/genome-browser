package genomebrowser.db.comments

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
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

/** B4.8 races on a throwaway committing database. A create racing the author's deleteAccount, and a reply or delete
  * racing it, are already covered verbatim by CommentConcurrencySuite and ReplyDeleteConcurrencySuite; this adds the
  * other user's reply in the deleting user's thread.
  */
class AccountDeletionConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("delconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private def reply(text: String) = NewReply(CommentId(UUID.randomUUID()), CommentBody.from(text).toOption.get)

  test("deleteAccount racing another user's reply in the deleting user's thread: both succeed, thread consistent") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        bob <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 15).toList.traverse { i =>
          for {
            us <- e.user(s"owner$i@example.org", s"Owner $i")
            (u, s) = us
            th = newThread(start = i.toLong * 10, end = i.toLong * 10 + 5)
            _ <- e.comments.createThread(u.id, th)
            rs <- (
              e.comments.reply(bob._1.id, th.id, reply(s"bob in $i")).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled.timeout(60.seconds)
            view <- e.repo.thread(th.id, Some(bob._1.id))
          } yield (rs, view)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((rep, del), view) =>
          assertEquals(List(rep, del).collect { case Left(t) => t.toString }, Nil)
          assertEquals(del, Right(DeleteAccountResult.Deleted))
          assert(rep.exists(_.isInstanceOf[ReplyResult.Created]), rep.toString)
          view match {
            case ThreadLookup.Found(d) =>
              assertEquals(d.commentCount, 2)
              assertEquals(d.comments.flatMap(_.author), List(Author.DeletedUser, Author.Named(bob._1.displayName)))
              assertEquals(d.comments.map(_.mine), List(false, true))
            case other => fail(s"$other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("deleteAccount racing the user's own createThread and reply and deleteComment together: no deadlock") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        owner <- e.user("owner@example.org", "Owner")
        rounds <- (1 to 15).toList.traverse { i =>
          for {
            us <- e.user(s"racer$i@example.org", s"Racer $i")
            (u, s) = us
            base = newThread(start = i.toLong * 10, end = i.toLong * 10 + 5)
            _ <- e.comments.createThread(owner._1.id, base)
            own = reply("mine")
            _ <- e.comments.reply(u.id, base.id, own)
            rs <- (
              e.comments.createThread(u.id, newThread(start = 900, end = 950)).attempt,
              e.comments.reply(u.id, base.id, reply("racing")).attempt,
              e.comments.deleteComment(u.id, own.id).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled.timeout(60.seconds)
          } yield rs
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (create, rep, del, acc) =>
          assertEquals(List(create, rep, del, acc).collect { case Left(t) => t.toString }, Nil)
          assertEquals(acc, Right(DeleteAccountResult.Deleted))
          assert(create.exists(r => r == CreateThreadResult.NotSignedIn || r.isInstanceOf[CreateThreadResult.Created]))
          assert(rep.exists(r => r == ReplyResult.NotSignedIn || r.isInstanceOf[ReplyResult.Created]))
          assert(del.exists(r => r == DeleteCommentResult.Deleted || r == DeleteCommentResult.NotSignedIn))
        }
        assertEquals(inv, Nil)
      }
    }
  }
}
