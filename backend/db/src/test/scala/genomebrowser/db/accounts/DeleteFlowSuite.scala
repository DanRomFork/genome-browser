package genomebrowser.db.accounts

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.PasswordFlowSuite.*
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.DatabaseSuite

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

/** DeleteAccount through AccountService: controllable clock, counting hasher, rollback transactor. */
class DeleteFlowSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def env(xa: Transactor[IO]): IO[Env] =
    for {
      c <- clock()
      base <- hasher()
      hc <- countingBoth(base)
      svc <- service(xa, c, hc._1)
    } yield Env(xa, c, svc, hc._2)

  private def au(u: User, s: SecretToken) = AuthenticatedUser(u, s.hash)

  private def row(xa: Transactor[IO], id: UserId): IO[DeleteRow] =
    sql"""SELECT id, email, display_name, password_hash, status, created_at, deleted_at, terms_version, terms_accepted_at
          FROM app_user WHERE id = ${id.value}""".query[DeleteRow].unique.transact(xa)

  private def n(xa: Transactor[IO], sql: String): IO[Long] = count(sql).transact(xa)

  dbTest("success: row anonymised, id/status/created_at/deleted_at/terms kept, everything personal gone") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s1) = us_
        s2 <- e.session()
        before <- row(xa, u.id)
        _ <- e.clock.advance(Duration.ofHours(2))
        at <- e.clock.now
        r <- e.svc.deleteAccount(au(u, s1), Pw)
        after <- row(xa, u.id)
        s1Alive <- e.hasSession(s1)
        s2Alive <- e.hasSession(s2)
      } yield {
        assertEquals(r, DeleteAccountResult.Deleted)
        assertEquals(after.id, u.id.value)
        assertEquals(after.status, "deleted")
        assertEquals((after.email, after.name, after.hash), (None, None, None))
        assertEquals(after.deletedAt, Some(at))
        assertEquals(after.created, before.created)
        assertEquals((after.terms, after.termsAt), (before.terms, before.termsAt))
        assert(!s1Alive && !s2Alive)
      }
    }
  }

  dbTest("success removes the user's resets (used and unused), invites (by email and used_by) and failures") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, _) = us_
        bob <- e.newUser(Bob)
        used <- e.reset()
        _ <- e.svc.resetPassword(used.token, e.next()) // used reset; also ends sessions
        s <- e.svc.logIn(Ann, "an entirely new passphrase").map {
          case LoginResult.LoggedIn(_, t) => t
          case x                          => sys.error(x.toString)
        }
        _ <- e.reset()
        _ <- e.extraReset(u.id)
        // an unused invite for the email (needs the email free for createInvite: insert directly)
        tok <- SecretTokens.generate[IO]
        now <- e.clock.now
        _ <- AccountSql.insertInvite(tok.hash.unsafeArray, Ann, now, now.plus(Duration.ofDays(7))).run.transact(xa)
        // bob's artifacts
        _ <- e.reset(Bob)
        _ <- e.failN(2, Bob)
        _ <- e.failN(2, Ann)
        // Ann changed her password via reset: use the new one
        invitesBefore <- n(xa, "SELECT count(*) FROM invite")
        r <- e.svc.deleteAccount(au(u, s), "an entirely new passphrase")
        resetsAnn <- n(xa, s"SELECT count(*) FROM password_reset WHERE user_id = ${u.id.value}")
        invAnn <- n(xa, s"SELECT count(*) FROM invite WHERE email = '$Ann' OR used_by = ${u.id.value}")
        failAnn <- n(xa, s"SELECT count(*) FROM login_failure WHERE email_key = '$Ann'")
        sessAnn <- n(xa, s"SELECT count(*) FROM session WHERE user_id = ${u.id.value}")
        // other users untouched
        resetsBob <- n(xa, s"SELECT count(*) FROM password_reset WHERE user_id = ${bob._1.id.value}")
        invBob <- n(xa, s"SELECT count(*) FROM invite WHERE used_by = ${bob._1.id.value}")
        failBob <- n(xa, s"SELECT count(*) FROM login_failure WHERE email_key = '$Bob'")
        bobAlive <- e.hasSession(bob._2)
        bobRow <- row(xa, bob._1.id)
        invitesAfter <- n(xa, "SELECT count(*) FROM invite")
      } yield {
        assertEquals(r, DeleteAccountResult.Deleted)
        assertEquals((resetsAnn, invAnn, failAnn, sessAnn), (0L, 0L, 0L, 0L))
        assertEquals(resetsBob, 1L)
        assertEquals(invBob, 1L)
        assertEquals(failBob, 2L)
        assert(bobAlive)
        assertEquals(bobRow.status, "active")
        assert(invitesBefore > invitesAfter)
      }
    }
  }

  dbTest("generic scan: no text/varchar column in schema public holds the old email or display name") { xa =>
    env(xa).flatMap { e =>
      val needleEmail = "scan.target@example.org"
      val needleName = "Scanname Zyx"
      for {
        us_ <- signUp(xa, e.clock, e.svc, needleEmail, needleName)
        (u, s) = us_
        _ <- e.session(needleEmail)
        _ <- e.svc.logIn(needleEmail, "wrong password here")
        tok <- SecretTokens.generate[IO]
        now <- e.clock.now
        _ <- AccountSql
          .insertInvite(tok.hash.unsafeArray, needleEmail, now, now.plus(Duration.ofDays(7)))
          .run
          .transact(xa)
        _ <- e.svc.deleteAccount(au(u, s), Pw)
        cols <- sql"""SELECT table_name, column_name FROM information_schema.columns
                      WHERE table_schema = 'public' AND data_type IN ('text', 'character varying')"""
          .query[(String, String)]
          .to[List]
          .transact(xa)
        hits <- cols.traverse { case (t, c) =>
          Fragment
            .const(s"""SELECT count(*) FROM "$t" WHERE "$c" ILIKE '%scan.target%' OR "$c" ILIKE '%Scanname%'""")
            .query[Long]
            .unique
            .transact(xa)
            .map(k => (t, c, k))
        }
      } yield {
        assert(cols.nonEmpty && cols.exists(_._1 == "app_user"), cols.toString)
        assertEquals(hits.filter(_._3 > 0), Nil)
      }
    }
  }

  dbTest("the V2 trigger rejects any update of the deleted row") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.svc.deleteAccount(au(u, s), Pw)
        r <- sql"UPDATE app_user SET terms_version = 'x' WHERE id = ${u.id.value}".update.run
          .transact(xa)
          .attempt
        r2 <- sql"UPDATE app_user SET deleted_at = ${t0.plusSeconds(1)} WHERE id = ${u.id.value}".update.run
          .transact(xa)
          .attempt
      } yield {
        assert(r.isLeft, r.toString)
        assert(r2.isLeft, r2.toString)
      }
    }
  }

  dbTest("afterwards: old sessions are rejected, old email cannot log in, a new invite creates a new user id") { xa =>
    env(xa).flatMap { e =>
      val sessions = SessionService.database[IO](xa, e.clock.now)
      for {
        us_ <- e.newUser()
        (u, s1) = us_
        s2 <- e.session()
        _ <- e.svc.deleteAccount(au(u, s1), Pw)
        a1 <- sessions.authenticate(s1)
        a2 <- sessions.authenticate(s2)
        login <- e.logIn(Ann, Pw)
        again <- e.svc.deleteAccount(au(u, s1), Pw)
        fresh <- e.newUser()
      } yield {
        assertEquals((a1, a2), (None, None))
        assertEquals(login, LoginResult.InvalidCredentials)
        assertEquals(again, DeleteAccountResult.NotSignedIn)
        assertNotEquals(fresh._1.id, u.id)
        assertEquals(fresh._1.email.value, Ann)
      }
    }
  }

  dbTest("wrong password: WrongPassword, counted, nothing deleted; one verify") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        r <- e.svc.deleteAccount(au(u, s), Bad)
        f <- e.failures()
        alive <- e.hasSession(s)
        rw <- row(xa, u.id)
        v <- e.counts.verifies.get
      } yield {
        assertEquals(r, DeleteAccountResult.WrongPassword)
        assertEquals(f, 1L)
        assert(alive)
        assertEquals(rw.status, "active")
        assertEquals(v, 1)
      }
    }
  }

  dbTest("success clears the failure rows; right password is not counted") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.svc.deleteAccount(au(u, s), Bad)
        _ <- e.svc.deleteAccount(au(u, s), Bad)
        f <- e.failures()
        r <- e.svc.deleteAccount(au(u, s), Pw)
        f2 <- e.failures()
      } yield {
        assertEquals(f, 2L)
        assertEquals(r, DeleteAccountResult.Deleted)
        assertEquals(f2, 0L)
      }
    }
  }

  dbTest("blocked: RateLimited with no hash, even for the right password; nothing deleted") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        _ <- e.wrongChange(au(u, s), 3)
        _ <- e.failN(2)
        v0 <- e.counts.verifies.get
        r <- e.svc.deleteAccount(au(u, s), Pw)
        v1 <- e.counts.verifies.get
        f <- e.failures()
        alive <- e.hasSession(s)
        // after the window it works again
        _ <- e.clock.advance(Duration.ofMinutes(16))
        ok <- e.svc.deleteAccount(au(u, s), Pw)
      } yield {
        r match {
          case DeleteAccountResult.RateLimited(ra) => assert(ra >= 1 && ra <= 900, ra.toString)
          case other                               => fail(s"expected RateLimited, got $other")
        }
        assertEquals(v1, v0)
        assertEquals(f, 5L)
        assert(alive)
        assertEquals(ok, DeleteAccountResult.Deleted)
      }
    }
  }

  dbTest("over-1024 password: WrongPassword without verify, counted") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        v0 <- e.counts.verifies.get
        r <- e.svc.deleteAccount(au(u, s), "p" * 1025)
        v1 <- e.counts.verifies.get
        f <- e.failures()
      } yield {
        assertEquals(r, DeleteAccountResult.WrongPassword)
        assertEquals(v1, v0)
        assertEquals(f, 1L)
      }
    }
  }

  dbTest("NotSignedIn: user already gone, or session ended before the call (no write)") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, s) = us_
        other <- e.session()
        _ <- sql"DELETE FROM session WHERE id_hash = ${s.hash.unsafeArray}".update.run.transact(xa)
        r <- e.svc.deleteAccount(au(u, s), Pw)
        otherAlive <- e.hasSession(other)
        rw <- row(xa, u.id)
      } yield {
        assertEquals(r, DeleteAccountResult.NotSignedIn)
        assert(otherAlive)
        assertEquals(rw.status, "active")
      }
    }
  }

  dbTest("NotSignedIn for a user id that does not exist and for a never-valid session token") { xa =>
    env(xa).flatMap { e =>
      for {
        us_ <- e.newUser()
        (u, _) = us_
        tok <- SecretTokens.generate[IO]
        r1 <- e.svc.deleteAccount(au(u, tok), Pw)
        r2 <- e.svc.deleteAccount(au(u.copy(id = UserId(999999)), tok), Pw)
        rw <- row(xa, u.id)
      } yield {
        assertEquals(r1, DeleteAccountResult.NotSignedIn)
        assertEquals(r2, DeleteAccountResult.NotSignedIn)
        assertEquals(rw.status, "active")
      }
    }
  }
}

private[accounts] final case class DeleteRow(
    id: Long,
    email: Option[String],
    name: Option[String],
    hash: Option[String],
    status: String,
    created: Instant,
    deletedAt: Option[Instant],
    terms: String,
    termsAt: Instant
)
