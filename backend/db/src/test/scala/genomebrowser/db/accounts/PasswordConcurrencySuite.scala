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

/** Committing transactor on a throwaway database (dropped afterwards), so the races use real connections. */
class PasswordConcurrencySuite extends CatsEffectSuite {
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
      name <- Resource.make(IO("pwconc_" + UUID.randomUUID().toString.replace("-", ""))) { n =>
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

  private def resetToken(xa: Transactor[IO], c: TestClock, address: String): IO[SecretToken] =
    AdminAccounts.database(xa, c.now).createResetLink(email(address)).map {
      case ResetLinkResult.Issued(i) => i.token
      case other                     => sys.error(s"$other")
    }

  test(
    "N parallel resets with one token: exactly one Reset, the rest InvalidToken, the winner's password is the one set"
  ) {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "ann@example.org")
        tok <- resetToken(xa, c, "ann@example.org")
        pws = (1 to 12).toList.map(i => s"brand new passphrase $i")
        results <- pws.parTraverse(pw => svc.resetPassword(tok, np(pw)).tupleLeft(pw))
        winners = results.collect { case (pw, ResetPasswordResult.Reset) => pw }
        used <- sql"SELECT count(*) FROM password_reset WHERE used_at IS NOT NULL".query[Long].unique.transact(xa)
        // Only the winner and one loser: trying all 12 would trip the 5-failure login limit
        // before the winner when it comes late in the list.
        loser = pws.find(pw => !winners.contains(pw)).get
        logins <- (winners :+ loser).traverse(pw => svc.logIn("ann@example.org", pw).tupleLeft(pw))
      } yield {
        assertEquals(winners.size, 1, results.toString)
        assertEquals(results.count(_._2 == ResetPasswordResult.InvalidToken), 11)
        assertEquals(used, 1L)
        val ok = logins.collect { case (pw, _: LoginResult.LoggedIn) => pw }
        assertEquals(ok, winners)
      }
    }
  }

  test("repeated rounds of parallel resets never yield two successes") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        _ <- signUp(xa, c, svc, "ann@example.org")
        counts <- (1 to 8).toList.traverse { i =>
          resetToken(xa, c, "ann@example.org").flatMap(tok =>
            List
              .tabulate(6)(j => svc.resetPassword(tok, np(s"passphrase round $i number $j")))
              .parSequence
              .map(_.count(_ == ResetPasswordResult.Reset))
          )
        }
      } yield assertEquals(counts, List.fill(8)(1))
    }
  }

  /** Verify of the first call that arrives while armed waits for `release`, after announcing itself in `entered`. */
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

  test("a login that verified the old password before a change cannot restore the old hash (rehash case)") {
    ready.use { xa =>
      for {
        c <- clock()
        fast <- hasher(Argon2Params.Fast)
        prod <- hasher(Argon2Params.Production)
        fastSvc <- service(xa, c, fast)
        us_ <- signUp(xa, c, fastSvc, "ann@example.org") // stored with a Fast hash, so a Production login rehashes
        (u, s) = us_
        armed <- Ref.of[IO, Boolean](false)
        entered <- Deferred[IO, Unit]
        release <- Deferred[IO, Unit]
        gated <- service(xa, c, new Gate(prod, armed, entered, release))
        _ <- armed.set(true)
        login <- gated.logIn("ann@example.org", Pw).start // verifies, then parks before its write transaction
        _ <- entered.get
        change <- gated.changePassword(au(u, s), Pw, np("an entirely new passphrase"))
        _ <- release.complete(())
        loginResult <- login.joinWithNever
        old <- gated.logIn("ann@example.org", Pw)
        fresh <- gated.logIn("ann@example.org", "an entirely new passphrase")
      } yield {
        assertEquals(change, ChangePasswordResult.Changed)
        assert(loginResult.isInstanceOf[LoginResult.LoggedIn] || loginResult == LoginResult.InvalidCredentials)
        assertEquals(old, LoginResult.InvalidCredentials)
        assert(fresh.isInstanceOf[LoginResult.LoggedIn], fresh.toString)
      }
    }
  }

  test("a login that verified the old password before a change does not leave a session behind") {
    ready.use { xa =>
      for {
        c <- clock()
        base <- hasher()
        svc0 <- service(xa, c, base)
        us_ <- signUp(xa, c, svc0, "ann@example.org")
        (u, s) = us_
        armed <- Ref.of[IO, Boolean](false)
        entered <- Deferred[IO, Unit]
        release <- Deferred[IO, Unit]
        gated <- service(xa, c, new Gate(base, armed, entered, release))
        _ <- armed.set(true)
        login <- gated.logIn("ann@example.org", Pw).start
        _ <- entered.get
        change <- gated.changePassword(au(u, s), Pw, np("an entirely new passphrase"))
        _ <- release.complete(())
        loginResult <- login.joinWithNever
        sessions <- sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)
      } yield {
        assertEquals(change, ChangePasswordResult.Changed)
        // Either the login is refused, or at most the sessions that the change itself kept.
        assert(
          loginResult == LoginResult.InvalidCredentials && sessions == 1L,
          s"login=$loginResult sessions=$sessions: a session created from the old password survives the change"
        )
      }
    }
  }

  test("racing a change with a rehashing login ends with exactly one consistent password") {
    ready.use { xa =>
      for {
        c <- clock()
        fast <- hasher(Argon2Params.Fast)
        prod <- hasher(Argon2Params.Production)
        fastSvc <- service(xa, c, fast)
        prodSvc <- service(xa, c, prod)
        outcomes <- (1 to 6).toList.traverse { i =>
          val address = s"user$i@example.org"
          for {
            us_ <- signUp(xa, c, fastSvc, address)
            (u, s) = us_
            both <- IO.both(
              prodSvc.logIn(address, Pw),
              prodSvc.changePassword(au(u, s), Pw, np(s"an entirely new passphrase $i"))
            )
            old <- prodSvc.logIn(address, Pw)
            fresh <- prodSvc.logIn(address, s"an entirely new passphrase $i")
          } yield (old, fresh, both._1.getClass.getSimpleName, both._2)
        }
      } yield outcomes.foreach { case (old, fresh, loginResult, change) =>
        // A change that loses to the login's rehash reports WrongPassword and writes nothing; one that wins
        // must leave only the new password working. Never a mix.
        if (change == ChangePasswordResult.Changed) {
          assertEquals(old, LoginResult.InvalidCredentials, s"login=$loginResult")
          assert(fresh.isInstanceOf[LoginResult.LoggedIn], fresh.toString)
        } else {
          assertEquals(change, ChangePasswordResult.WrongPassword, s"login=$loginResult")
          assert(old.isInstanceOf[LoginResult.LoggedIn], old.toString)
          assertEquals(fresh, LoginResult.InvalidCredentials)
        }
      }
    }
  }

  test("change, reset and login for one user in parallel: no deadlock, exactly one writer wins, consistent end state") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        rounds <- (1 to 100).toList.traverse { i =>
          val address = s"race$i@example.org"
          val changed = s"changed passphrase $i"
          val resetPw = s"reset passphrase $i"
          for {
            us_ <- signUp(xa, c, svc, address)
            (u, s) = us_
            _ <- svc.logIn(address, Pw) // a second session that must go
            tok <- resetToken(xa, c, address)
            outcomes <- (
              svc.changePassword(au(u, s), Pw, np(changed)).attempt,
              svc.resetPassword(tok, np(resetPw)).attempt,
              svc.logIn(address, Pw).attempt
            ).parTupled.timeout(30.seconds)
            sessions <-
              sql"SELECT s.id_hash FROM session s JOIN app_user u ON u.id = s.user_id WHERE u.email = $address"
                .query[Array[Byte]]
                .to[List]
                .transact(xa)
            sessionRows = sessions.map(_.toSeq)
            // Which of the three passwords works at the end (a successful login adds a session, so this is last).
            working <- List(Pw, changed, resetPw).filterA(pw =>
              svc.logIn(address, pw).map(_.isInstanceOf[LoginResult.LoggedIn])
            )
          } yield (outcomes, sessionRows, s.hash.unsafeArray.toSeq, working, changed, resetPw)
        }
      } yield rounds.foreach { case ((change, reset, login), sessions, keptSession, working, changed, resetPw) =>
        val errors = List(change, reset, login).collect { case Left(e) => e.toString }
        assertEquals(errors, Nil)
        val changeWon = change == Right(ChangePasswordResult.Changed)
        val resetWon = reset == Right(ResetPasswordResult.Reset)
        assert(changeWon != resetWon, s"exactly one writer must win: $change / $reset")
        if (resetWon) {
          assertEquals(working, List(resetPw))
          assertEquals(
            sessions.size,
            0,
            s"a reset ends every session, and nothing may be created from the old password: change=$change login=$login"
          )
          assert(
            change == Right(ChangePasswordResult.NotSignedIn) || change == Right(ChangePasswordResult.WrongPassword)
          )
        } else {
          assertEquals(working, List(changed))
          assertEquals(sessions, List(keptSession), "only the changing session remains")
          assertEquals(reset, Right(ResetPasswordResult.InvalidToken))
        }
      }
    }
  }

  private def parked(xa: Transactor[IO], c: TestClock) =
    for {
      base <- hasher()
      armed <- Ref.of[IO, Boolean](false)
      entered <- Deferred[IO, Unit]
      release <- Deferred[IO, Unit]
      svc <- service(xa, c, new Gate(base, armed, entered, release))
    } yield (svc, armed, entered, release)

  test("a reset that commits between the change's verify and write: the change does not succeed") {
    ready.use { xa =>
      for {
        c <- clock()
        us_ <- parked(xa, c)
        (svc, armed, entered, release) = us_
        ann <- signUp(xa, c, svc, "ann@example.org")
        (u, s) = ann
        tok <- resetToken(xa, c, "ann@example.org")
        _ <- armed.set(true)
        change <- svc.changePassword(au(u, s), Pw, np("passphrase from the change")).start
        _ <- entered.get
        reset <- svc.resetPassword(tok, np("passphrase from the reset"))
        _ <- release.complete(())
        changeResult <- change.joinWithNever
        viaChange <- svc.logIn("ann@example.org", "passphrase from the change")
        viaReset <- svc.logIn("ann@example.org", "passphrase from the reset")
      } yield {
        assertEquals(reset, ResetPasswordResult.Reset)
        assert(changeResult != ChangePasswordResult.Changed, changeResult.toString)
        assertEquals(viaChange, LoginResult.InvalidCredentials)
        assert(viaReset.isInstanceOf[LoginResult.LoggedIn], viaReset.toString)
      }
    }
  }

  test("two concurrent changes from the same old password: exactly one Changed, the other WrongPassword") {
    ready.use { xa =>
      for {
        c <- clock()
        us_ <- parked(xa, c)
        (svc, armed, entered, release) = us_
        ann <- signUp(xa, c, svc, "ann@example.org")
        (u, s) = ann
        _ <- armed.set(true)
        first <- svc.changePassword(au(u, s), Pw, np("passphrase from the first")).start
        _ <- entered.get
        second <- svc.changePassword(au(u, s), Pw, np("passphrase from the second"))
        _ <- release.complete(())
        firstResult <- first.joinWithNever
        viaFirst <- svc.logIn("ann@example.org", "passphrase from the first")
        viaSecond <- svc.logIn("ann@example.org", "passphrase from the second")
      } yield {
        assertEquals(second, ChangePasswordResult.Changed)
        assertEquals(firstResult, ChangePasswordResult.WrongPassword)
        assertEquals(viaFirst, LoginResult.InvalidCredentials)
        assert(viaSecond.isInstanceOf[LoginResult.LoggedIn], viaSecond.toString)
      }
    }
  }

  test("a change whose own session ended mid-way is NotSignedIn and writes nothing") {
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
        before <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
        _ <- armed.set(true)
        change <- svc.changePassword(au(u, s), Pw, np("passphrase from the change")).start
        _ <- entered.get
        _ <- sql"DELETE FROM session WHERE id_hash = ${s.hash.unsafeArray}".update.run.transact(xa)
        _ <- release.complete(())
        result <- change.joinWithNever
        after <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
        otherAlive <- sql"SELECT count(*) FROM session WHERE id_hash = ${other.hash.unsafeArray}"
          .query[Long]
          .unique
          .transact(xa)
        tokenStillWorks <- svc.resetPassword(tok, np("passphrase from the reset"))
      } yield {
        assertEquals(result, ChangePasswordResult.NotSignedIn)
        assertEquals(after, before)
        assertEquals(otherAlive, 1L, "no other session was deleted")
        assertEquals(tokenStillWorks, ResetPasswordResult.Reset, "the reset link was not deleted")
      }
    }
  }

  test("a login for one user while another user with expired sessions is reset never deadlocks") {
    ready.use { xa =>
      for {
        c <- clock()
        h <- hasher()
        svc <- service(xa, c, h)
        results <- (1 to 60).toList.traverse { i =>
          val victim = s"victim$i@example.org"
          val others = (1 to 3).toList.map(j => s"other${i}x$j@example.org")
          for {
            vu <- signUp(xa, c, svc, victim)
            expired <- List.fill(4)(()).traverse(_ => SecretTokens.generate[IO])
            _ <- expired.traverse_ { t =>
              AccountSql
                .insertSession(
                  t.hash.unsafeArray,
                  vu._1.id.value,
                  t0.minus(java.time.Duration.ofDays(40)),
                  t0.minus(java.time.Duration.ofDays(10))
                )
                .run
                .transact(xa)
            }
            _ <- others.traverse_(o => signUp(xa, c, svc, o))
            tok <- resetToken(xa, c, victim)
            outcomes <- (
              svc.resetPassword(tok, np(s"victim new passphrase $i")).attempt,
              others.traverse(o => svc.logIn(o, Pw).attempt)
            ).parTupled.timeout(30.seconds)
          } yield outcomes
        }
      } yield {
        val errors = results.flatMap { case (r, ls) => (r :: ls).collect { case Left(e) => e.toString } }
        assertEquals(errors, Nil)
        results.foreach { case (r, ls) =>
          assertEquals(r, Right(ResetPasswordResult.Reset))
          ls.foreach(l => assert(l.exists(_.isInstanceOf[LoginResult.LoggedIn]), l.toString))
        }
      }
    }
  }

  test("two parallel logins with the right password on a Fast-hash user, one overtaking the other's rehash") {
    ready.use { xa =>
      for {
        c <- clock()
        fast <- hasher(Argon2Params.Fast)
        prod <- hasher(Argon2Params.Production)
        fastSvc <- service(xa, c, fast)
        _ <- signUp(xa, c, fastSvc, "ann@example.org")
        armed <- Ref.of[IO, Boolean](false)
        entered <- Deferred[IO, Unit]
        release <- Deferred[IO, Unit]
        // The first login to compute a replacement hash parks until the second has finished entirely.
        gated = new PasswordHasher[IO] {
          def hash(p: NewPassword): IO[PasswordHash] =
            prod.hash(p).flatTap { _ =>
              armed.getAndSet(false).flatMap(a => (entered.complete(()) *> release.get).whenA(a))
            }
          def verify(p: Password, h: PasswordHash): IO[Boolean] = prod.verify(p, h)
          def needsRehash(h: PasswordHash): Boolean = prod.needsRehash(h)
        }
        svc <- service(xa, c, gated)
        _ <- armed.set(true)
        first <- svc.logIn("ann@example.org", Pw).start
        _ <- entered.get
        second <- svc.logIn("ann@example.org", Pw)
        _ <- release.complete(())
        firstResult <- first.joinWithNever
        stored <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
        sessions <- sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)
        again <- svc.logIn("ann@example.org", Pw)
      } yield {
        assert(second.isInstanceOf[LoginResult.LoggedIn], second.toString)
        assert(firstResult.isInstanceOf[LoginResult.LoggedIn], firstResult.toString)
        assert(stored.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"), stored)
        assertEquals(sessions, 3L) // sign-up plus both logins
        assert(again.isInstanceOf[LoginResult.LoggedIn])
      }
    }
  }
}
