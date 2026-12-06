package genomebrowser.db.accounts

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

class AccountFlowSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private val Day = Duration.ofDays(1)
  private val Idle = Duration.ofDays(30)

  private def loggedIn(r: LoginResult): (User, SecretToken) = r match {
    case LoginResult.LoggedIn(u, s) => (u, s)
    case other                      => fail(s"expected LoggedIn, got $other")
  }

  private def sessionTimes(xa: Transactor[IO], token: SecretToken): IO[Option[(Instant, Instant)]] =
    sql"SELECT last_used_at, expires_at FROM session WHERE id_hash = ${token.hash.unsafeArray}"
      .query[(Instant, Instant)]
      .option
      .transact(xa)

  private case class Env(
      xa: Transactor[IO],
      clock: TestClock,
      accounts: AccountService[IO],
      sessions: SessionService[IO]
  )

  private def env(xa: Transactor[IO]): IO[Env] =
    for {
      c <- clock()
      h <- hasher()
      a <- service(xa, c, h)
    } yield Env(xa, c, a, SessionService.database(xa, c.now))

  // ---- sessions

  dbTest("a session from sign-up authenticates as that user") { xa =>
    env(xa).flatMap { e =>
      signUp(xa, e.clock, e.accounts, "ann@example.org", "Ann").flatMap { case (user, session) =>
        e.sessions.authenticate(session).map { au =>
          assertEquals(au.map(_.user), Some(user))
          assertEquals(au.map(_.session), Some(session.hash))
          assertEquals(user.email.value, "ann@example.org")
          assertEquals(user.displayName.value, "Ann")
        }
      }
    }
  }

  dbTest("sessions and invites are stored only as SHA-256 digests") { xa =>
    env(xa).flatMap { e =>
      for {
        token <- invite(xa, e.clock, "ann@example.org")
        res <- e.accounts.signUp(newAccount(token, "ann@example.org"))
        session = res match {
          case SignUpResult.SignedUp(_, s) => s
          case other                       => fail(s"$other")
        }
        stored <- sql"SELECT encode(id_hash, 'hex') FROM session".query[String].to[List].transact(xa)
        storedInvite <- sql"SELECT encode(token_hash, 'hex') FROM invite".query[String].to[List].transact(xa)
        leaks <-
          sql"""SELECT count(*) FROM session s WHERE position(convert_to(${session.value}, 'UTF8') in s.id_hash) > 0"""
            .query[Long]
            .unique
            .transact(xa)
      } yield {
        assertEquals(stored, List(sha256Hex(session.value)))
        assertEquals(storedInvite, List(sha256Hex(token.value)))
        assertEquals(leaks, 0L)
      }
    }
  }

  dbTest("an unknown session id authenticates nobody") { xa =>
    env(xa).flatMap { e =>
      SecretTokens.generate[IO].flatMap(e.sessions.authenticate).map(assertEquals(_, None))
    }
  }

  dbTest("idle expiry is exactly 30 days after sign-up") { xa =>
    env(xa).flatMap { e =>
      for {
        p_s <- signUp(xa, e.clock, e.accounts)
        s = p_s._2
        p_l <- e.accounts.logIn("ann@example.org", Pw).map(loggedIn)
        s2 = p_l._2 // same creation time, so the same expiry; used to probe "just before" without sliding s
        _ <- e.clock.set(t0.plus(Idle).minusNanos(1000))
        before <- e.sessions.authenticate(s2)
        _ <- e.clock.set(t0.plus(Idle))
        atExpiry <- e.sessions.authenticate(s)
      } yield {
        assert(before.isDefined, "valid just before 30 days")
        assertEquals(atExpiry, None)
      }
    }
  }

  dbTest("an expired session stays rejected, and the next login of anyone removes it") { xa =>
    env(xa).flatMap { e =>
      for {
        p_s <- signUp(xa, e.clock, e.accounts)
        s = p_s._2
        _ <- e.clock.set(t0.plus(Idle).plus(Day))
        rejected <- e.sessions.authenticate(s)
        stillThere <- sessionTimes(xa, s)
        _ <- e.accounts.logIn("ann@example.org", Pw)
        gone <- sessionTimes(xa, s)
      } yield {
        assertEquals(rejected, None)
        assert(stillThere.isDefined, "authenticate itself does not need to delete")
        assertEquals(gone, None)
      }
    }
  }

  dbTest("no write within the hour; touched after it; expiry slides") { xa =>
    env(xa).flatMap { e =>
      for {
        p_s <- signUp(xa, e.clock, e.accounts)
        s = p_s._2
        _ <- e.clock.set(t0.plusSeconds(3599))
        _ <- e.sessions.authenticate(s)
        untouched <- sessionTimes(xa, s)
        _ <- e.clock.set(t0.plusSeconds(3600))
        _ <- e.sessions.authenticate(s)
        touched <- sessionTimes(xa, s)
        day20 = t0.plus(Duration.ofDays(20))
        _ <- e.clock.set(day20)
        _ <- e.sessions.authenticate(s)
        slid <- sessionTimes(xa, s)
        _ <- e.clock.set(day20.plus(Idle))
        expired <- e.sessions.authenticate(s)
      } yield {
        assertEquals(untouched, Some((t0, t0.plus(Idle))))
        assertEquals(touched, Some((t0.plusSeconds(3600), t0.plusSeconds(3600).plus(Idle))))
        // Used again on day 20: the expiry slides to day 50, and then it is exactly 30 days idle.
        assertEquals(slid, Some((day20, day20.plus(Idle))))
        assertEquals(expired, None)
      }
    }
  }

  dbTest("logout (end) deletes only that session") { xa =>
    env(xa).flatMap { e =>
      for {
        p_s1 <- signUp(xa, e.clock, e.accounts)
        s1 = p_s1._2
        p_s2 <- e.accounts.logIn("ann@example.org", Pw).map(loggedIn)
        s2 = p_s2._2
        p_other <- signUp(xa, e.clock, e.accounts, "bob@example.org", "Bob")
        other = p_other._2
        _ <- e.sessions.end(s1.hash)
        a1 <- e.sessions.authenticate(s1)
        a2 <- e.sessions.authenticate(s2)
        a3 <- e.sessions.authenticate(other)
        _ <- e.sessions.end(s1.hash) // ending an ended session is fine
      } yield {
        assertEquals(a1, None)
        assert(a2.isDefined)
        assert(a3.isDefined)
      }
    }
  }

  dbTest("a deleted (anonymised) user's session is rejected") { xa =>
    env(xa).flatMap { e =>
      for {
        p_s <- signUp(xa, e.clock, e.accounts)
        s = p_s._2
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = ${t0.plusSeconds(5)}""".update.run.transact(xa)
        au <- e.sessions.authenticate(s)
        login <- e.accounts.logIn("ann@example.org", Pw)
      } yield {
        assertEquals(au, None)
        assertEquals(login, LoginResult.InvalidCredentials)
      }
    }
  }

  dbTest("insertSession gives no session to a deleted user") { xa =>
    env(xa).flatMap { e =>
      for {
        p_u <- signUp(xa, e.clock, e.accounts)
        u = p_u._1
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = ${t0.plusSeconds(5)}""".update.run.transact(xa)
        n <- AccountSql.insertSession(Array.fill[Byte](32)(7), u.id.value, t0, t0.plus(Idle)).run.transact(xa)
      } yield assertEquals(n, 0)
    }
  }

  // ---- sign-up (db level)

  dbTest("sign-up creates the user and session, uses the invite and stores the terms version") { xa =>
    env(xa).flatMap { e =>
      for {
        p_u <- signUp(xa, e.clock, e.accounts, " Researcher@Example.ORG".trim, "A. Researcher")
        u = p_u._1
        terms <- sql"SELECT terms_version, created_at FROM app_user".query[(String, Instant)].unique.transact(xa)
        used <- sql"SELECT used_by FROM invite".query[Long].unique.transact(xa)
        sessions <- count("SELECT count(*) FROM session").transact(xa)
      } yield {
        assertEquals(u.email.value, "researcher@example.org")
        assertEquals(terms, (Terms.CurrentVersion, t0))
        assertEquals(used, u.id.value)
        assertEquals(sessions, 1L)
      }
    }
  }

  dbTest("sign-up with a padded, mixed-case email stores it normalised") { xa =>
    env(xa).flatMap { e =>
      for {
        token <- invite(xa, e.clock, "ann@example.org")
        res <- e.accounts.signUp(newAccount(token, "  Ann@Example.ORG  "))
        stored <- sql"SELECT email FROM app_user".query[String].unique.transact(xa)
      } yield {
        assert(res.isInstanceOf[SignUpResult.SignedUp], res.toString)
        assertEquals(stored, "ann@example.org")
      }
    }
  }

  dbTest("a used, unknown or expired invite gives InvalidInvite") { xa =>
    env(xa).flatMap { e =>
      for {
        token <- invite(xa, e.clock, "ann@example.org")
        first <- e.accounts.signUp(newAccount(token, "ann@example.org"))
        reused <- e.accounts.signUp(newAccount(token, "ann@example.org"))
        unknown <- SecretTokens.generate[IO].flatMap(t => e.accounts.signUp(newAccount(t, "zed@example.org")))
        old <- invite(xa, e.clock, "bob@example.org")
        _ <- e.clock.set(t0.plus(AccountPolicy.TokenLifetime))
        expired <- e.accounts.signUp(newAccount(old, "bob@example.org"))
      } yield {
        assert(first.isInstanceOf[SignUpResult.SignedUp])
        assertEquals(reused, SignUpResult.InvalidInvite)
        assertEquals(unknown, SignUpResult.InvalidInvite)
        assertEquals(expired, SignUpResult.InvalidInvite)
      }
    }
  }

  dbTest("an email that differs from the invite gives EmailMismatch and leaves the invite unused") { xa =>
    env(xa).flatMap { e =>
      for {
        token <- invite(xa, e.clock, "ann@example.org")
        res <- e.accounts.signUp(newAccount(token, "eve@example.org"))
        unused <- count("SELECT count(*) FROM invite WHERE used_at IS NULL").transact(xa)
        users <- count("SELECT count(*) FROM app_user").transact(xa)
        again <- e.accounts.signUp(newAccount(token, "ann@example.org"))
      } yield {
        assertEquals(res, SignUpResult.EmailMismatch)
        assertEquals(unused, 1L)
        assertEquals(users, 0L)
        assert(again.isInstanceOf[SignUpResult.SignedUp])
      }
    }
  }

  dbTest("a second invite for an email that has since signed up gives EmailTaken") { xa =>
    env(xa).flatMap { e =>
      for {
        t1 <- invite(xa, e.clock, "ann@example.org")
        t2 <- invite(xa, e.clock, "ann@example.org")
        r1 <- e.accounts.signUp(newAccount(t1, "ann@example.org"))
        r2 <- e.accounts.signUp(newAccount(t2, "ann@example.org", "Other"))
        blocked <- AdminAccounts.database(xa, e.clock.now).createInvite(email("ann@example.org"))
      } yield {
        assert(r1.isInstanceOf[SignUpResult.SignedUp])
        assertEquals(r2, SignUpResult.EmailTaken)
        assertEquals(blocked, InviteResult.EmailInUse)
      }
    }
  }

  // ---- login

  dbTest("login returns the user and a new session valid for 30 days") { xa =>
    env(xa).flatMap { e =>
      for {
        p_u <- signUp(xa, e.clock, e.accounts)
        u = p_u._1
        _ <- e.clock.advance(Day)
        p_u2s <- e.accounts.logIn("ann@example.org", Pw).map(loggedIn)
        u2 = p_u2s._1
        s = p_u2s._2
        times <- sessionTimes(xa, s)
        au <- e.sessions.authenticate(s)
      } yield {
        assertEquals(u2, u.copy())
        assertEquals(times, Some((t0.plus(Day), t0.plus(Day).plus(Idle))))
        assertEquals(au.map(_.user), Some(u))
      }
    }
  }

  dbTest("login normalises the email: padding and case are ignored") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts)
        r <- e.accounts.logIn("  ANN@Example.ORG\t", Pw)
      } yield assert(r.isInstanceOf[LoginResult.LoggedIn], r.toString)
    }
  }

  dbTest("login accepts an NFKC-equivalent password") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts, password = "ｃｏｒｒｅｃｔ horse battery")
        r <- e.accounts.logIn("ann@example.org", Pw)
      } yield assert(r.isInstanceOf[LoginResult.LoggedIn], r.toString)
    }
  }

  dbTest("wrong password, unknown email, empty email and a deleted user's email are all InvalidCredentials") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts)
        _ <- signUp(xa, e.clock, e.accounts, "gone@example.org", "Gone")
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = $t0 WHERE email = 'gone@example.org'""".update.run.transact(xa)
        rs <- List(
          ("ann@example.org", "wrong password here"),
          ("nobody@example.org", Pw),
          ("", Pw),
          ("   ", Pw),
          ("gone@example.org", Pw),
          ("x" * 400 + "@example.org", Pw),
          ("ann@example.org", ""),
          ("not an email", "x")
        ).traverse { case (m, p) => e.accounts.logIn(m, p) }
        users <- count("SELECT count(*) FROM app_user").transact(xa)
      } yield {
        assertEquals(rs, List.fill(rs.size)(LoginResult.InvalidCredentials))
        assertEquals(users, 2L)
      }
    }
  }

  dbTest("exactly one hash verification per attempt, whether or not the account exists") { xa =>
    for {
      c <- clock()
      base <- hasher()
      p_hcalls <- counting(base)
      h = p_hcalls._1
      calls = p_hcalls._2
      svc <- service(xa, c, h)
      _ <- signUp(xa, c, svc)
      _ <- signUp(xa, c, svc, "gone@example.org", "Gone")
      _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                 status = 'deleted', deleted_at = $t0 WHERE email = 'gone@example.org'""".update.run.transact(xa)
      counted = (m: String, p: String) => calls.set(0) *> svc.logIn(m, p) *> calls.get
      wrong <- counted("ann@example.org", "wrong password here")
      unknown <- counted("nobody@example.org", "wrong password here")
      deleted <- counted("gone@example.org", Pw)
      empty <- counted("", Pw)
      good <- counted("ann@example.org", Pw)
      tooLong <- counted("ann@example.org", "p" * 1025)
    } yield {
      assertEquals((wrong, unknown, deleted, empty, good), (1, 1, 1, 1, 1))
      assertEquals(tooLong, 0) // documented: an over-long attempt is invalid without hashing
    }
  }

  dbTest("an over-long email is InvalidCredentials after exactly one verify; 320 chars goes through the lookup") { xa =>
    for {
      c <- clock()
      base <- hasher()
      p_h <- counting(base)
      h = p_h._1
      calls = p_h._2
      svc <- service(xa, c, h)
      _ <- signUp(xa, c, svc)
      local320 = "x" * 308 + "@example.org" // 320 characters
      local321 = "x" * 309 + "@example.org"
      r320 <- calls.set(0) *> svc.logIn(local320, Pw)
      n320 <- calls.get
      r321 <- calls.set(0) *> svc.logIn(local321, Pw)
      n321 <- calls.get
      padded <- calls.set(0) *> svc.logIn("  " + local320 + "  ", Pw) // trimmed length decides
      nPadded <- calls.get
    } yield {
      assertEquals((local320.length, local321.length), (320, 321))
      assertEquals((r320, n320), (LoginResult.InvalidCredentials, 1))
      assertEquals((r321, n321), (LoginResult.InvalidCredentials, 1))
      assertEquals((padded, nPadded), (LoginResult.InvalidCredentials, 1))
    }
  }

  dbTest("parallel logins create distinct sessions, all valid") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts)
        rs <- List.fill(5)(()).parTraverse(_ => e.accounts.logIn("ann@example.org", Pw).map(loggedIn))
        tokens = rs.map(_._2.value)
        auth <- rs.traverse(r => e.sessions.authenticate(r._2))
        rows <- count("SELECT count(*) FROM session").transact(xa)
      } yield {
        assertEquals(tokens.distinct.size, 5)
        assert(auth.forall(_.isDefined))
        assertEquals(rows, 6L) // sign-up session plus five logins (the throttle allows five attempts per window)
      }
    }
  }

  dbTest("a hash made with weaker parameters is replaced by the current ones on login") { xa =>
    for {
      c <- clock()
      fast <- hasher(Argon2Params.Fast)
      prod <- hasher(Argon2Params.Production)
      fastSvc <- service(xa, c, fast)
      prodSvc <- service(xa, c, prod)
      _ <- signUp(xa, c, fastSvc)
      before <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      r <- prodSvc.logIn("ann@example.org", Pw)
      after <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      again <- prodSvc.logIn("ann@example.org", Pw)
      bad <- prodSvc.logIn("ann@example.org", "wrong password here")
    } yield {
      assert(before.startsWith("$argon2id$v=19$m=16,t=1,p=1$"), before)
      assert(r.isInstanceOf[LoginResult.LoggedIn])
      assert(after.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"), after)
      assert(again.isInstanceOf[LoginResult.LoggedIn])
      assertEquals(bad, LoginResult.InvalidCredentials)
    }
  }

  dbTest("rehash with a stale expected hash updates nothing and keeps the newer stored hash") { xa =>
    for {
      c <- clock()
      fast <- hasher(Argon2Params.Fast)
      fastSvc <- service(xa, c, fast)
      p_u <- signUp(xa, c, fastSvc)
      id = p_u._1.id.value
      stored <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      newer = "$argon2id$v=19$m=16,t=1,p=1$bmV3ZXI$bmV3ZXJoYXNo"
      _ <- sql"UPDATE app_user SET password_hash = $newer".update.run.transact(xa)
      stale <- AccountSql.rehashPassword(id, stored, "$argon2id$replacement").run.transact(xa)
      current <- AccountSql.rehashPassword(id, newer, "$argon2id$replacement").run.transact(xa)
      after <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
    } yield {
      assertEquals(stale, 0)
      assertEquals(current, 1)
      assertEquals(after, "$argon2id$replacement")
    }
  }

  /** A login whose rehash is computed while another request replaces the stored hash with `replacement`. */
  private def loginRacingWith(xa: Transactor[IO], replacement: IO[PasswordHash]) =
    for {
      c <- clock()
      fast <- hasher(Argon2Params.Fast)
      prod <- hasher(Argon2Params.Production)
      fastSvc <- service(xa, c, fast)
      _ <- signUp(xa, c, fastSvc)
      newer <- replacement
      armed <- Ref.of[IO, Boolean](false)
      racing = new PasswordHasher[IO] {
        def hash(p: NewPassword): IO[PasswordHash] =
          prod.hash(p) <* armed.get.flatMap(on =>
            IO.whenA(on)(sql"UPDATE app_user SET password_hash = ${newer.value}".update.run.transact(xa).void)
          )
        def verify(p: Password, h: PasswordHash): IO[Boolean] = prod.verify(p, h)
        def needsRehash(h: PasswordHash): Boolean = prod.needsRehash(h)
      }
      svc <- service(xa, c, racing)
      _ <- armed.set(true)
      r <- svc.logIn("ann@example.org", Pw)
      after <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      sessions <- count("SELECT count(*) FROM session").transact(xa)
      failures <- count("SELECT count(*) FROM login_failure").transact(xa)
    } yield (r, newer.value, after, sessions, failures)

  private def hashFor(password: String): IO[PasswordHash] =
    hasher(Argon2Params.Production).flatMap(h =>
      h.hash(NewPassword.from(password).fold(e => sys.error(e.message), identity))
    )

  dbTest("a login whose hash was replaced by one for a different password is refused, and the newer hash survives") {
    xa =>
      loginRacingWith(xa, hashFor("some entirely other passphrase")).map { case (r, newer, after, sessions, failures) =>
        assertEquals(r, LoginResult.InvalidCredentials)
        assertEquals(after, newer)
        assertEquals(sessions, 1L, "only the sign-up session; the refused login creates none")
        assertEquals(failures, 1L, "the failure stays recorded")
      }
  }

  dbTest(
    "a login whose hash was replaced by another hash of the same password still gets a session; the newer hash survives"
  ) { xa =>
    loginRacingWith(xa, hashFor(Pw)).map { case (r, newer, after, sessions, failures) =>
      assert(r.isInstanceOf[LoginResult.LoggedIn], r.toString)
      assertEquals(after, newer)
      assertEquals(sessions, 2L)
      assertEquals(failures, 0L)
    }
  }

  dbTest("a hasher failure while re-verifying after a lost rehash race propagates; it is not InvalidCredentials") {
    xa =>
      for {
        c <- clock()
        fast <- hasher(Argon2Params.Fast)
        prod <- hasher(Argon2Params.Production)
        fastSvc <- service(xa, c, fast)
        _ <- signUp(xa, c, fastSvc)
        newer <- hashFor(Pw)
        verifies <- Ref.of[IO, Int](0)
        armed <- Ref.of[IO, Boolean](false)
        boom = new RuntimeException("hasher unavailable")
        racing = new PasswordHasher[IO] {
          def hash(p: NewPassword): IO[PasswordHash] =
            prod.hash(p) <* armed.get.flatMap(on =>
              IO.whenA(on)(sql"UPDATE app_user SET password_hash = ${newer.value}".update.run.transact(xa).void)
            )
          def verify(p: Password, h: PasswordHash): IO[Boolean] =
            verifies.updateAndGet(_ + 1).flatMap(n => if (n >= 2) IO.raiseError(boom) else prod.verify(p, h))
          def needsRehash(h: PasswordHash): Boolean = prod.needsRehash(h)
        }
        svc <- service(xa, c, racing)
        _ <- armed.set(true)
        r <- svc.logIn("ann@example.org", Pw).attempt
        sessions <- count("SELECT count(*) FROM session").transact(xa)
      } yield {
        assertEquals(r.left.map(_.getMessage), Left("hasher unavailable"))
        assertEquals(sessions, 1L)
      }
  }

  dbTest("a failed login does not rehash or create a session") { xa =>
    for {
      c <- clock()
      fast <- hasher(Argon2Params.Fast)
      prod <- hasher(Argon2Params.Production)
      fastSvc <- service(xa, c, fast)
      prodSvc <- service(xa, c, prod)
      _ <- signUp(xa, c, fastSvc)
      before <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      _ <- prodSvc.logIn("ann@example.org", "wrong password here")
      after <- sql"SELECT password_hash FROM app_user".query[String].unique.transact(xa)
      sessions <- count("SELECT count(*) FROM session").transact(xa)
    } yield {
      assertEquals(after, before)
      assertEquals(sessions, 1L)
    }
  }
}
