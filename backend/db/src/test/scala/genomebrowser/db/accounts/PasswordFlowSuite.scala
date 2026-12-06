package genomebrowser.db.accounts

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite

import java.time.Duration
import scala.concurrent.duration.*

/** Password change and reset through AccountService: controllable clock, counting hasher, rollback transactor. */
class PasswordFlowSuite extends DatabaseSuite {
  import PasswordFlowSuite.*

  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val Next = "an entirely new passphrase"
  private val Window = Duration.ofMinutes(15)
  private val ProductionPrefix = "$argon2id$v=19$m=19456,t=2,p=1$"

  private def env(xa: Transactor[IO], params: Argon2Params = Argon2Params.Fast): IO[Env] =
    for {
      c <- clock()
      base <- hasher(params)
      hc <- countingBoth(base)
      svc <- service(xa, c, hc._1)
    } yield Env(xa, c, svc, hc._2)

  private def au(u: User, s: SecretToken) = AuthenticatedUser(u, s.hash)

  // ---- reset

  dbTest("reset: new password works, old does not; the hash is Production Argon2; token consumed") { xa =>
    for {
      fast <- env(xa)
      us_ <- fast.newUser()
      (u, _) = us_
      tok <- fast.reset()
      prod <- env(xa, Argon2Params.Production)
      oldHash <- prod.hashOf(Ann)
      r <- prod.svc.resetPassword(tok.token, prod.next())
      newHash <- prod.hashOf(Ann)
      old <- prod.logIn(Ann, Pw)
      fresh <- prod.logIn(Ann, Next)
      used <- sql"SELECT count(*) FROM password_reset WHERE used_at IS NOT NULL".query[Long].unique.transact(xa)
    } yield {
      assertEquals(r, ResetPasswordResult.Reset)
      assertNotEquals(newHash, oldHash)
      assert(oldHash.startsWith("$argon2id$v=19$m=16,t=1,p=1$"), oldHash)
      assert(newHash.startsWith(ProductionPrefix), newHash)
      assertEquals(old, LoginResult.InvalidCredentials)
      assert(fresh.isInstanceOf[LoginResult.LoggedIn], fresh.toString)
      assertEquals(used, 1L)
      assertEquals(u.email.value, Ann)
    }
  }

  dbTest("reset: ends every session of the user, creates none, leaves other users alone") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (_, s1) = us_
        _ <- e.session()
        us_ <- e.newUser(Bob)
        (_, bobSession) = us_
        tok <- e.reset()
        before <- e.sessionCount()
        r <- e.svc.resetPassword(tok.token, e.next())
        after <- e.sessionCount()
        s1Alive <- e.hasSession(s1)
        bobAlive <- e.hasSession(bobSession)
      } yield {
        assertEquals(before, 2L)
        assertEquals(r, ResetPasswordResult.Reset)
        assertEquals(after, 0L)
        assert(!s1Alive)
        assert(bobAlive, "another user's session survives")
      }
    }
  }

  dbTest("reset: a second use of the token is InvalidToken and changes nothing") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        first <- e.svc.resetPassword(tok.token, e.next())
        h1 <- e.hashOf(Ann)
        second <- e.svc.resetPassword(tok.token, e.next("yet another passphrase"))
        h2 <- e.hashOf(Ann)
      } yield {
        assertEquals(first, ResetPasswordResult.Reset)
        assertEquals(second, ResetPasswordResult.InvalidToken)
        assertEquals(h1, h2)
      }
    }
  }

  dbTest("reset: unknown token is InvalidToken") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        stranger <- SecretTokens.generate[IO]
        r <- e.svc.resetPassword(stranger, e.next())
        old <- e.logIn(Ann, Pw)
      } yield {
        assertEquals(r, ResetPasswordResult.InvalidToken)
        assert(old.isInstanceOf[LoginResult.LoggedIn])
      }
    }
  }

  dbTest("reset: expiry is exact; a token works until one microsecond before expires_at") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        _ <- e.clock.set(tok.expiresAt.minusNanos(1000))
        r <- e.svc.resetPassword(tok.token, e.next())
      } yield {
        assertEquals(tok.expiresAt, t0.plus(AccountPolicy.TokenLifetime))
        assertEquals(r, ResetPasswordResult.Reset)
      }
    }
  }

  dbTest("reset: at exactly expires_at the token is expired, and the password is unchanged") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        before <- e.hashOf(Ann)
        _ <- e.clock.set(tok.expiresAt)
        r <- e.svc.resetPassword(tok.token, e.next())
        _ <- e.clock.set(tok.expiresAt.plusSeconds(3600))
        later <- e.svc.resetPassword(tok.token, e.next())
        after <- e.hashOf(Ann)
      } yield {
        assertEquals(r, ResetPasswordResult.InvalidToken)
        assertEquals(later, ResetPasswordResult.InvalidToken)
        assertEquals(before, after)
      }
    }
  }

  dbTest("reset: expiry follows the service clock, not the database clock") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        // The database's now() is 2026+; the service clock is far in the past, so the token must still be valid.
        _ <- e.clock.set(t0.minus(Duration.ofDays(365)))
        r <- e.svc.resetPassword(tok.token, e.next())
      } yield assertEquals(r, ResetPasswordResult.Reset)
    }
  }

  dbTest("reset: a deleted user's token is InvalidToken") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = $t0""".update.run.transact(xa)
        r <- e.svc.resetPassword(tok.token, e.next())
        hashes <- sql"SELECT count(*) FROM app_user WHERE password_hash IS NOT NULL".query[Long].unique.transact(xa)
        used <- sql"SELECT count(*) FROM password_reset WHERE used_at IS NOT NULL".query[Long].unique.transact(xa)
      } yield {
        assertEquals(r, ResetPasswordResult.InvalidToken)
        assertEquals(hashes, 0L, "the anonymised row must stay without a hash")
        assertEquals(used, 0L)
      }
    }
  }

  dbTest("reset: the user's other unused reset links die; other users' links survive") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, _) = us_
        us_ <- e.newUser(Bob)
        (b, _) = us_
        tok <- e.reset()
        other <- e.extraReset(u.id)
        bobTok <- e.reset(Bob)
        r <- e.svc.resetPassword(tok.token, e.next())
        again <- e.svc.resetPassword(other, e.next("yet another passphrase"))
        left <- e.unusedResets(u.id)
        bobLeft <- e.unusedResets(b.id)
        bobR <- e.svc.resetPassword(bobTok.token, e.next())
      } yield {
        assertEquals(r, ResetPasswordResult.Reset)
        assertEquals(again, ResetPasswordResult.InvalidToken)
        assertEquals(left, 0L)
        assertEquals(bobLeft, 1L)
        assertEquals(bobR, ResetPasswordResult.Reset)
      }
    }
  }

  dbTest("reset: login failures of the email are cleared, so a throttled account can sign in") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        _ <- e.failN(5)
        blocked <- e.logIn(Ann, Pw)
        _ <- e.failN(0, Bob)
        r <- e.svc.resetPassword(tok.token, e.next())
        rows <- e.failures()
        ok <- e.logIn(Ann, Next)
      } yield {
        assert(blocked.isInstanceOf[LoginResult.RateLimited], blocked.toString)
        assertEquals(r, ResetPasswordResult.Reset)
        assertEquals(rows, 0L)
        assert(ok.isInstanceOf[LoginResult.LoggedIn], ok.toString)
      }
    }
  }

  dbTest("reset: other emails' failures are not cleared") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        _ <- e.newUser(Bob)
        tok <- e.reset()
        _ <- e.failN(2, Bob)
        _ <- e.svc.resetPassword(tok.token, e.next())
        bob <- e.failures(Bob)
      } yield assertEquals(bob, 2L)
    }
  }

  dbTest("reset: runs no verify and exactly one hash") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.newUser()
        tok <- e.reset()
        _ <- e.counts.verifies.set(0)
        _ <- e.counts.hashes.set(0)
        _ <- e.svc.resetPassword(tok.token, e.next())
        v <- e.counts.verifies.get
        h <- e.counts.hashes.get
      } yield assertEquals((v, h), (0, 1))
    }
  }

  // ---- change

  dbTest("change: succeeds; old password stops working, new one works; Production hash") { xa =>
    for {
      fast <- env(xa)
      us_ <- fast.newUser()
      (u, s) = us_
      prod <- env(xa, Argon2Params.Production)
      before <- prod.hashOf(Ann)
      r <- prod.svc.changePassword(au(u, s), Pw, prod.next())
      after <- prod.hashOf(Ann)
      old <- prod.logIn(Ann, Pw)
      fresh <- prod.logIn(Ann, Next)
    } yield {
      assertEquals(r, ChangePasswordResult.Changed)
      assertNotEquals(before, after)
      assert(after.startsWith(ProductionPrefix), after)
      assertEquals(old, LoginResult.InvalidCredentials)
      assert(fresh.isInstanceOf[LoginResult.LoggedIn], fresh.toString)
    }
  }

  dbTest("change: current session stays, every other session is deleted, other users untouched") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s1) = us_
        s2 <- e.session()
        s3 <- e.session()
        us_ <- e.newUser(Bob)
        (_, bobS) = us_
        r <- e.svc.changePassword(au(u, s2), Pw, e.next())
        a1 <- e.hasSession(s1)
        a2 <- e.hasSession(s2)
        a3 <- e.hasSession(s3)
        bob <- e.hasSession(bobS)
      } yield {
        assertEquals(r, ChangePasswordResult.Changed)
        assertEquals((a1, a2, a3, bob), (false, true, false, true))
      }
    }
  }

  dbTest("change: the user's unused reset links are deleted, other users' are not") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        us_ <- e.newUser(Bob)
        (b, _) = us_
        tok <- e.reset()
        extra <- e.extraReset(u.id)
        _ <- e.reset(Bob)
        r <- e.svc.changePassword(au(u, s), Pw, e.next())
        left <- e.unusedResets(u.id)
        bobLeft <- e.unusedResets(b.id)
        t1 <- e.svc.resetPassword(tok.token, e.next("yet another passphrase"))
        t2 <- e.svc.resetPassword(extra, e.next("yet another passphrase"))
      } yield {
        assertEquals(r, ChangePasswordResult.Changed)
        assertEquals((left, bobLeft), (0L, 1L))
        assertEquals((t1, t2), (ResetPasswordResult.InvalidToken, ResetPasswordResult.InvalidToken))
      }
    }
  }

  dbTest("change: success clears the email's failures, and only that email's") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.newUser(Bob)
        _ <- e.failN(2, Bob)
        _ <- e.failN(3)
        r <- e.svc.changePassword(au(u, s), Pw, e.next())
        mine <- e.failures()
        bob <- e.failures(Bob)
      } yield {
        assertEquals(r, ChangePasswordResult.Changed)
        assertEquals((mine, bob), (0L, 2L))
      }
    }
  }

  dbTest("change: wrong current password is WrongPassword, counted, and changes nothing") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        s2 <- e.session()
        tok <- e.reset()
        before <- e.hashOf(Ann)
        _ <- e.counts.hashes.set(0)
        r <- e.svc.changePassword(au(u, s), Bad, e.next())
        after <- e.hashOf(Ann)
        rows <- e.failures()
        sessions <- e.sessionCount()
        hashes <- e.counts.hashes.get
        stillAlive <- e.hasSession(s2)
        resets <- e.unusedResets(u.id)
      } yield {
        assertEquals(r, ChangePasswordResult.WrongPassword)
        assertEquals(before, after)
        assertEquals(rows, 1L)
        assertEquals(sessions, 2L)
        assert(stillAlive)
        assertEquals(resets, 1L)
        assertEquals(hashes, 0, "no new hash for a wrong current password")
        assert(tok.token.value.nonEmpty)
      }
    }
  }

  dbTest("change: a current password over 1024 units is wrong, counted, and not verified") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.counts.verifies.set(0)
        r <- e.svc.changePassword(au(u, s), "p" * 1025, e.next())
        rows <- e.failures()
        v <- e.counts.verifies.get
        atLimit <- e.svc.changePassword(au(u, s), "p" * 1024, e.next())
        rows2 <- e.failures()
      } yield {
        assertEquals(r, ChangePasswordResult.WrongPassword)
        assertEquals(rows, 1L)
        assertEquals(v, 0)
        assertEquals(atLimit, ChangePasswordResult.WrongPassword)
        assertEquals(rows2, 2L)
      }
    }
  }

  dbTest("change: five wrong attempts, the sixth is RateLimited with no verify, no hash, nothing recorded") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        first <- e.wrongChange(au(u, s), 5) // t0 .. t0+4s; clock now t0+5s
        _ <- e.counts.verifies.set(0)
        _ <- e.counts.hashes.set(0)
        before <- e.hashOf(Ann)
        sixth <- e.svc.changePassword(au(u, s), Pw, e.next()) // the correct password is not even tried
        v <- e.counts.verifies.get
        h <- e.counts.hashes.get
        rows <- e.failures()
        after <- e.hashOf(Ann)
      } yield {
        assertEquals(first, List.fill(5)(ChangePasswordResult.WrongPassword))
        assertEquals(sixth, ChangePasswordResult.RateLimited(895L))
        assertEquals((v, h), (0, 0))
        assertEquals(rows, 5L)
        assertEquals(before, after)
      }
    }
  }

  dbTest("change: allowed again exactly when the oldest failure leaves the window") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.wrongChange(au(u, s), 5)
        _ <- e.clock.set(t0.plus(Window).minusSeconds(1))
        before <- e.svc.changePassword(au(u, s), Pw, e.next())
        _ <- e.clock.set(t0.plus(Window))
        at <- e.svc.changePassword(au(u, s), Pw, e.next())
      } yield {
        assertEquals(before, ChangePasswordResult.RateLimited(1L))
        assertEquals(at, ChangePasswordResult.Changed)
      }
    }
  }

  dbTest("failures are shared with /login: 3 wrong changes + 2 wrong logins block both; success clears") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.wrongChange(au(u, s), 3)
        _ <- e.failN(2)
        change <- e.svc.changePassword(au(u, s), Pw, e.next())
        login <- e.logIn(Ann, Pw)
        rows <- e.failures()
        // after the window, success clears
        _ <- e.clock.advance(Window)
        ok <- e.svc.changePassword(au(u, s), Pw, e.next())
        rows2 <- e.failures()
      } yield {
        assert(change.isInstanceOf[ChangePasswordResult.RateLimited], change.toString)
        assert(login.isInstanceOf[LoginResult.RateLimited], login.toString)
        assertEquals(rows, 5L)
        assertEquals(ok, ChangePasswordResult.Changed)
        assertEquals(rows2, 0L)
      }
    }
  }

  dbTest("failures are shared with /login: 4 mixed failures then a correct change succeeds and clears them") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.wrongChange(au(u, s), 2)
        _ <- e.failN(2)
        r <- e.svc.changePassword(au(u, s), Pw, e.next())
        rows <- e.failures()
        // the throttle starts from zero: four new failures do not block
        _ <- e.failN(4)
        ok <- e.logIn(Ann, Next)
      } yield {
        assertEquals(r, ChangePasswordResult.Changed)
        assertEquals(rows, 0L)
        assert(ok.isInstanceOf[LoginResult.LoggedIn], ok.toString)
      }
    }
  }

  dbTest("change: exactly one verify of the current password and one hash on success") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.counts.verifies.set(0)
        _ <- e.counts.hashes.set(0)
        _ <- e.svc.changePassword(au(u, s), Pw, e.next())
        v <- e.counts.verifies.get
        h <- e.counts.hashes.get
      } yield assertEquals((v, h), (1, 1))
    }
  }

  dbTest("change: NFKC-equivalent current password is accepted") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        fullwidth = Pw.map(c => if (c == ' ') '　' else (c + 0xfee0).toChar)
        r <- e.svc.changePassword(au(u, s), fullwidth, e.next())
      } yield assertEquals(r, ChangePasswordResult.Changed)
    }
  }

  private def anonymise(xa: Transactor[IO]): IO[Unit] =
    sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
          status = 'deleted', deleted_at = $t0""".update.run.transact(xa).void

  dbTest("change: a user deleted before the call is NotSignedIn; no failure row, no verify, no hash") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- anonymise(xa)
        _ <- e.counts.verifies.set(0)
        _ <- e.counts.hashes.set(0)
        r <- e.svc.changePassword(au(u, s), Pw, e.next())
        rows <- e.failures()
        v <- e.counts.verifies.get
        h <- e.counts.hashes.get
        hashes <- sql"SELECT count(*) FROM app_user WHERE password_hash IS NOT NULL".query[Long].unique.transact(xa)
      } yield {
        assertEquals(r, ChangePasswordResult.NotSignedIn)
        assertEquals(rows, 0L)
        assertEquals((v, h), (0, 0))
        assertEquals(hashes, 0L)
      }
    }
  }

  dbTest("change: a user deleted before the call does not accumulate failures however often it is retried") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- anonymise(xa)
        rs <- List.fill(8)(()).traverse(_ => e.svc.changePassword(au(u, s), Bad, e.next()))
        rows <- e.failures()
      } yield {
        assertEquals(rs, List.fill(8)(ChangePasswordResult.NotSignedIn))
        assertEquals(rows, 0L)
      }
    }
  }

  dbTest(
    "change: a user deleted while the current password is verified is NotSignedIn and the key's failures are cleared"
  ) { xa =>
    for {
      c <- clock()
      base <- hasher()
      armed <- Ref.of[IO, Boolean](false)
      deleting = new PasswordHasher[IO] {
        def hash(password: NewPassword): IO[PasswordHash] = base.hash(password)
        def verify(password: Password, hash: PasswordHash): IO[Boolean] =
          base.verify(password, hash) <* armed.getAndSet(false).flatMap(a => anonymise(xa).whenA(a))
        def needsRehash(hash: PasswordHash): Boolean = base.needsRehash(hash)
      }
      svc <- service(xa, c, deleting)
      us_ <- signUp(xa, c, svc)
      (u, s) = us_
      _ <- (1 to 2).toList.traverse_(_ => svc.logIn(Ann, Bad))
      _ <- armed.set(true)
      r <- svc.changePassword(au(u, s), Pw, NewPassword.from(Next).toOption.get)
      rows <- sql"SELECT count(*) FROM login_failure WHERE email_key = $Ann".query[Long].unique.transact(xa)
      hashes <- sql"SELECT count(*) FROM app_user WHERE password_hash IS NOT NULL".query[Long].unique.transact(xa)
    } yield {
      assertEquals(r, ChangePasswordResult.NotSignedIn)
      assertEquals(rows, 0L)
      assertEquals(hashes, 0L, "the anonymised row must not receive a hash")
    }
  }
}

private[accounts] object PasswordFlowSuite {
  val Ann = "ann@example.org"
  val Bob = "bob@example.org"
  val Bad = "wrong password here"

  /** Counts verify and hash calls. */
  final case class Counts(verifies: Ref[IO, Int], hashes: Ref[IO, Int])

  def countingBoth(inner: PasswordHasher[IO]): IO[(PasswordHasher[IO], Counts)] =
    (Ref.of[IO, Int](0), Ref.of[IO, Int](0)).mapN { (v, h) =>
      val d = new PasswordHasher[IO] {
        def hash(password: NewPassword): IO[PasswordHash] = h.update(_ + 1) *> inner.hash(password)
        def verify(password: Password, hash: PasswordHash): IO[Boolean] =
          v.update(_ + 1) *> inner.verify(password, hash)
        def needsRehash(hash: PasswordHash): Boolean = inner.needsRehash(hash)
      }
      (d, Counts(v, h))
    }

  final case class Env(xa: Transactor[IO], clock: TestClock, svc: AccountService[IO], counts: Counts) {
    def next(pw: String = "an entirely new passphrase"): NewPassword =
      NewPassword.from(pw).fold(e => sys.error(e.message), identity)
    def newUser(address: String = Ann): IO[(User, SecretToken)] = signUp(xa, clock, svc, address)
    def reset(address: String = Ann): IO[IssuedToken] =
      AdminAccounts.database(xa, clock.now).createResetLink(email(address)).map {
        case ResetLinkResult.Issued(i) => i
        case other                     => sys.error(s"no reset: $other")
      }

    /** Another unused reset for the same user (createResetLink would delete the earlier one). */
    def extraReset(userId: UserId): IO[SecretToken] =
      for {
        tok <- SecretTokens.generate[IO]
        at <- clock.now
        _ <- AccountSql
          .insertReset(tok.hash.unsafeArray, userId.value, at, at.plus(AccountPolicy.TokenLifetime))
          .run
          .transact(xa)
      } yield tok
    def logIn(address: String, pw: String): IO[LoginResult] = svc.logIn(address, pw)
    def session(address: String = Ann): IO[SecretToken] =
      svc.logIn(address, Pw).map {
        case LoginResult.LoggedIn(_, s) => s
        case other                      => sys.error(s"login failed: $other")
      }
    def hashOf(address: String): IO[String] =
      sql"SELECT password_hash FROM app_user WHERE email = $address".query[String].unique.transact(xa)
    def sessionCount(address: String = Ann): IO[Long] =
      sql"SELECT count(*) FROM session s JOIN app_user u ON u.id = s.user_id WHERE u.email = $address"
        .query[Long]
        .unique
        .transact(xa)
    def hasSession(t: SecretToken): IO[Boolean] =
      sql"SELECT count(*) FROM session WHERE id_hash = ${t.hash.unsafeArray}"
        .query[Long]
        .unique
        .transact(xa)
        .map(_ == 1L)
    def unusedResets(userId: UserId): IO[Long] =
      sql"SELECT count(*) FROM password_reset WHERE user_id = ${userId.value} AND used_at IS NULL"
        .query[Long]
        .unique
        .transact(xa)
    def failures(key: String = Ann): IO[Long] =
      sql"SELECT count(*) FROM login_failure WHERE email_key = $key".query[Long].unique.transact(xa)
    def failN(n: Int, address: String = Ann): IO[Unit] =
      List.fill(n)(()).traverse_(_ => logIn(address, Bad) *> clock.advance(Duration.ofSeconds(1)))
    def wrongChange(who: AuthenticatedUser, n: Int): IO[List[ChangePasswordResult]] =
      List.fill(n)(()).traverse(_ => svc.changePassword(who, Bad, next()) <* clock.advance(Duration.ofSeconds(1)))
  }

}
