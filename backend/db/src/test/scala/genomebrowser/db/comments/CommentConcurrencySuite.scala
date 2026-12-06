package genomebrowser.db.comments

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.DeleteAccountResult
import genomebrowser.db.comments.CommentTestSupport.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.TestDatabase
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}

import java.sql.DriverManager
import java.util.UUID
import scala.concurrent.duration.*

/** Thread-create races on a throwaway committing database (dropped afterwards). */
class CommentConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("cmtconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
        adminConn(_.createStatement().execute(s"DROP DATABASE IF EXISTS $n WITH (FORCE)")).void
      }
      _ <- Resource.eval(adminConn(_.createStatement().execute(s"CREATE DATABASE $name")))
      db = database()
      url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
      xa <- Database.transactor[IO](DbConfig(url, db.username, db.password, 16))
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
      _ <- Resource.eval(registerCatalog(xa))
    } yield xa

  private def rowsFor(xa: Transactor[IO], id: UUID): IO[(Long, Long, Long)] =
    (
      count(s"SELECT count(*) FROM thread WHERE id = '$id'").transact(xa),
      count(s"SELECT count(*) FROM anchor_version WHERE thread_id = '$id'").transact(xa),
      count(s"SELECT count(*) FROM comment WHERE thread_id = '$id'").transact(xa)
    ).tupled

  test("N parallel creates of one id by one author: one Created, the rest Replayed, one set of rows") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        us <- e.user("ann@example.org")
        rounds <- (1 to 10).toList.traverse { _ =>
          val req = newThread()
          List.fill(8)(e.comments.createThread(us._1.id, req).attempt).parSequence.timeout(60.seconds).flatMap { rs =>
            rowsFor(xa, req.id.value).map((rs, _))
          }
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case (rs, rows) =>
          assertEquals(rs.collect { case Left(x) => x.toString }, Nil)
          val ok = rs.collect { case Right(r) => r }
          assertEquals(ok.count(_.isInstanceOf[CreateThreadResult.Created]), 1, ok.toString)
          assertEquals(ok.count(_.isInstanceOf[CreateThreadResult.Replayed]), 7, ok.toString)
          assertEquals(rows, (1L, 1L, 1L))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("two authors racing the same id: one Created, the other Conflict, one set of rows") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 20).toList.traverse { _ =>
          val req = newThread()
          (e.comments.createThread(a._1.id, req).attempt, e.comments.createThread(b._1.id, req).attempt).parTupled
            .timeout(60.seconds)
            .flatMap(rs => rowsFor(xa, req.id.value).map((rs, _)))
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((x, y), rows) =>
          assertEquals(List(x, y).collect { case Left(t) => t.toString }, Nil)
          val rs = List(x, y).collect { case Right(r) => r }
          assertEquals(rs.count(_.isInstanceOf[CreateThreadResult.Created]), 1, rs.toString)
          assertEquals(rs.count(_ == CreateThreadResult.Conflict), 1, rs.toString)
          assertEquals(rows, (1L, 1L, 1L))
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("a create racing deleteAccount of its author: no deadlock, consistent outcome") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        rounds <- (1 to 25).toList.traverse { i =>
          for {
            us <- e.user(s"race$i@example.org", s"Racer $i")
            (u, s) = us
            req = newThread()
            rs <- (
              e.comments.createThread(u.id, req).attempt,
              e.accounts.deleteAccount(AuthenticatedUser(u, s.hash), Pw).attempt
            ).parTupled.timeout(60.seconds)
            rows <- rowsFor(xa, req.id.value)
            shown <- e.repo.thread(req.id, None)
          } yield (rs, rows, shown)
        }
        inv <- e.invariants
      } yield {
        rounds.foreach { case ((create, del), rows, shown) =>
          assertEquals(List(create, del).collect { case Left(t) => t.toString }, Nil)
          assertEquals(del, Right(DeleteAccountResult.Deleted))
          create match {
            case Right(_: CreateThreadResult.Created) =>
              assertEquals(rows, (1L, 1L, 1L))
              shown match {
                case ThreadLookup.Found(d) =>
                  assertEquals(d.comments.flatMap(_.author), List(genomebrowser.domain.comments.Author.DeletedUser))
                case other => fail(s"$other")
              }
            case Right(CreateThreadResult.NotSignedIn) =>
              assertEquals(rows, (0L, 0L, 0L))
              assertEquals(shown, ThreadLookup.NotFound)
            case other => fail(s"unexpected $other")
          }
        }
        assertEquals(inv, Nil)
      }
    }
  }

  test("reads racing replies, deletes and hides: every Found is one consistent snapshot") {
    ready.use { xa =>
      for {
        c <- clock()
        e <- envWithoutCatalog(xa, c)
        a <- e.user("ann@example.org", "Ann")
        b <- e.user("bob@example.org", "Bob")
        rounds <- (1 to 15).toList.traverse { _ =>
          val req = newThread()
          val id = req.id
          // Each step adds a reply and then removes the previous one or the new one, so the last visible comment moves.
          def writer: IO[Unit] = (1 to 20).toList.traverse_ { i =>
            e.addComment(id, if (i % 2 == 0) a._1.id else b._1.id, s"reply $i").flatMap { added =>
              i % 3 match {
                case 0 => e.setStatus(added, "deleted")
                case 1 => e.setStatus(added, "hidden")
                case _ => IO.unit
              }
            }
          }
          val reader: IO[List[ThreadLookup]] = e.repo.thread(id, Some(a._1.id)).replicateA(60)
          for {
            // Each round starts after the previous one left the 20-per-hour window.
            _ <- c.advance(java.time.Duration.ofHours(2))
            _ <- e.comments.createThread(a._1.id, req)
            rs <- (writer, List.fill(6)(reader).parSequence).parTupled.timeout(2.minutes).map(_._2.flatten)
          } yield rs
        }
        inv <- e.invariants
      } yield {
        val all = rounds.flatten
        assert(all.nonEmpty)
        all.foreach {
          case ThreadLookup.Found(d) =>
            assert(d.comments.nonEmpty, "Found with no comments")
            assertEquals(d.comments.last.status, genomebrowser.domain.comments.CommentStatus.Visible, d.toString)
            assertEquals(
              d.commentCount,
              d.comments.count(_.status == genomebrowser.domain.comments.CommentStatus.Visible),
              d.toString
            )
          case other => fail(s"unexpected $other")
        }
        assertEquals(inv, Nil)
      }
    }
  }
}
