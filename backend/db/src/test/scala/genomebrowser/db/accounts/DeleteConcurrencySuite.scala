package genomebrowser.db.accounts

import cats.effect.{Deferred, IO, Ref, Resource}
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

/** Account deletion races on a throwaway committing database (dropped afterwards). */
class DeleteConcurrencySuite extends CatsEffectSuite {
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
    } yield xa

  private def np(s: String): NewPassword = NewPassword.from(s).fold(e => sys.error(e.message), identity)
  private def au(u: User, s: SecretToken) = AuthenticatedUser(u, s.hash)
  private def num(xa: Transactor[IO], sql: String): IO[Long] = count(sql).transact(xa)

  private def resetToken(xa: Transactor[IO], c: TestClock, address: String): IO[SecretToken] =
    AdminAccounts.database(xa, c.now).createResetLink(email(address)).map {
      case ResetLinkResult.Issued(i) => i.token
      case other                     => sys.error(s"$other")
    }

  private final class Gate(
      inner: PasswordHasher[IO],
      armed: Ref[IO, Boolean],
      entered: Deferred[IO, Unit],
      release: Deferred[IO, Unit]
  ) extends PasswordHasher[IO] {
    def hash(password: NewPassword): IO[PasswordHash] = inner.hash(password)
    def verify(password: Password, hash: PasswordHash): IO[Boolean] =
      inner.verify(password, hash).flatTap { _ =>
        armed.getAndSet(false).flatMap(a => (entered.complete(()) *> release.get).whenA(a))
      }
    def needsRehash(hash: PasswordHash): Boolean = inner.needsRehash(hash)
  }

  private def parked(xa: Transactor[IO], c: TestClock) =
    for {
      base <- hasher()
      armed <- Ref.of[IO, Boolean](false)
      entered <- Deferred[IO, Unit]
      release <- Deferred[IO, Unit]
      svc <- service(xa, c, new Gate(base, armed, entered, release))
    } yield (svc, armed, entered, release)

  test("two parallel deletes: exactly one Deleted, the other NotSignedIn (many rounds)") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        rounds <- (1 to 25).toList.traverse { i =>
          for {
            us_ <- signUp(xa, c, svc, s"par$i@example.org")
            (u, s) = us_
            rs <- List.fill(2)(svc.deleteAccount(au(u, s), Pw).attempt).parSequence.timeout(30.seconds)
          } yield rs
        }
      } yield rounds.foreach { rs =>
        assertEquals(rs.collect { case Left(e) => e.toString }, Nil)
        val rights = rs.collect { case Right(r) => r }
        assertEquals(rights.count(_ == DeleteAccountResult.Deleted), 1, rs.toString)
        assertEquals(rights.count(_ == DeleteAccountResult.NotSignedIn), 1, rs.toString)
      }
    }
  }

  test("delete racing a password change and a reset: no deadlock or error, consistent end state") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        rounds <- (1 to 60).toList.traverse { i =>
          val address = s"race$i@example.org"
          for {
            us_ <- signUp(xa, c, svc, address)
            (u, s) = us_
            _ <- svc.logIn(address, Pw)
            tok <- resetToken(xa, c, address)
            outcomes <- (
              svc.deleteAccount(au(u, s), Pw).attempt,
              svc.changePassword(au(u, s), Pw, np(s"changed passphrase $i")).attempt,
              svc.resetPassword(tok, np(s"reset passphrase $i")).attempt
            ).parTupled.timeout(30.seconds)
            status <- sql"SELECT status FROM app_user WHERE id = ${u.id.value}".query[String].unique.transact(xa)
            sessions <- num(xa, s"SELECT count(*) FROM session WHERE user_id = ${u.id.value}")
            resets <- num(xa, s"SELECT count(*) FROM password_reset WHERE user_id = ${u.id.value}")
            personal <- num(
              xa,
              s"SELECT count(*) FROM app_user WHERE id = ${u.id.value} AND (email IS NOT NULL OR display_name IS NOT NULL OR password_hash IS NOT NULL)"
            )
            leaked <- num(xa, s"SELECT count(*) FROM invite WHERE email = '$address'")
          } yield (outcomes, status, sessions, resets, personal, leaked)
        }
      } yield rounds.foreach { case ((del, change, reset), status, sessions, resets, personal, leaked) =>
        val errors = List(del, change, reset).collect { case Left(e) => e.toString }
        assertEquals(errors, Nil)
        val deleted = del == Right(DeleteAccountResult.Deleted)
        assertEquals(status == "deleted", deleted, s"$del $status")
        if (deleted) {
          assertEquals((sessions, resets, personal, leaked), (0L, 0L, 0L, 0L))
        } else {
          assert(
            del == Right(DeleteAccountResult.WrongPassword) || del == Right(DeleteAccountResult.NotSignedIn),
            del.toString
          )
          assertEquals(personal, 1L)
        }
      }
    }
  }

  test("hash changed by a concurrent change between verify and write: WrongPassword, nothing deleted") {
    ready.use { xa =>
      for {
        c <- clock()
        us_ <- parked(xa, c)
        (svc, armed, entered, release) = us_
        ann <- signUp(xa, c, svc, "ann@example.org")
        (u, s) = ann
        _ <- armed.set(true)
        del <- svc.deleteAccount(au(u, s), Pw).start
        _ <- entered.get
        change <- svc.changePassword(au(u, s), Pw, np("passphrase from the change"))
        _ <- release.complete(())
        r <- del.joinWithNever
        status <- sql"SELECT status FROM app_user".query[String].unique.transact(xa)
        sessions <- num(xa, "SELECT count(*) FROM session")
        login <- svc.logIn("ann@example.org", "passphrase from the change")
      } yield {
        assertEquals(change, ChangePasswordResult.Changed)
        assertEquals(r, DeleteAccountResult.WrongPassword)
        assertEquals(status, "active")
        assertEquals(sessions, 1L)
        assert(login.isInstanceOf[LoginResult.LoggedIn], login.toString)
      }
    }
  }

  test("session ended between verify and write: NotSignedIn, nothing deleted, other sessions and resets intact") {
    ready.use { xa =>
      for {
        c <- clock()
        us_ <- parked(xa, c)
        (svc, armed, entered, release) = us_
        ann <- signUp(xa, c, svc, "ann@example.org")
        (u, s) = ann
        other <- svc.logIn("ann@example.org", Pw).map {
          case LoginResult.LoggedIn(_, t) => t
          case x                          => sys.error(x.toString)
        }
        tok <- resetToken(xa, c, "ann@example.org")
        _ <- armed.set(true)
        del <- svc.deleteAccount(au(u, s), Pw).start
        _ <- entered.get
        _ <- sql"DELETE FROM session WHERE id_hash = ${s.hash.unsafeArray}".update.run.transact(xa)
        _ <- release.complete(())
        r <- del.joinWithNever
        status <- sql"SELECT status FROM app_user".query[String].unique.transact(xa)
        otherAlive <- num(xa, s"SELECT count(*) FROM session WHERE id_hash = '\\x${sha256Hex(other.value)}'")
        resets <- num(xa, "SELECT count(*) FROM password_reset")
        resetWorks <- svc.resetPassword(tok, np("passphrase from the reset"))
      } yield {
        assertEquals(r, DeleteAccountResult.NotSignedIn)
        assertEquals(status, "active")
        assertEquals(otherAlive, 1L)
        assertEquals(resets, 1L)
        assertEquals(resetWorks, ResetPasswordResult.Reset)
      }
    }
  }

  test("user deleted by another request between verify and write: NotSignedIn") {
    ready.use { xa =>
      for {
        c <- clock()
        us_ <- parked(xa, c)
        (svc, armed, entered, release) = us_
        ann <- signUp(xa, c, svc, "ann@example.org")
        (u, s) = ann
        _ <- armed.set(true)
        first <- svc.deleteAccount(au(u, s), Pw).start
        _ <- entered.get
        second <- svc.deleteAccount(au(u, s), Pw)
        _ <- release.complete(())
        firstResult <- first.joinWithNever
      } yield {
        assertEquals(second, DeleteAccountResult.Deleted)
        assertEquals(firstResult, DeleteAccountResult.NotSignedIn)
      }
    }
  }
}
