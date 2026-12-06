package genomebrowser.db.accounts

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.accounts.LoginThrottleFlowSuite.*
import genomebrowser.testkit.DatabaseSuite

import java.time.{Duration, Instant}
import scala.concurrent.duration.*

/** Login rate limit through AccountService, with a controllable clock (rollback transactor). */
class LoginThrottleFlowSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def env(xa: Transactor[IO], users: List[String] = List(Ann)): IO[Env] =
    for {
      c <- clock()
      base <- hasher()
      hc <- counting(base)
      svc <- service(xa, c, hc._1)
      _ <- users.traverse_(u => signUp(xa, c, svc, u, "User"))
      _ <- hc._2.set(0)
    } yield Env(xa, c, svc, hc._2)

  test("LoginResult.RateLimited carries the seconds") {
    assertEquals(LoginResult.RateLimited(5).retryAfterSeconds, 5L)
  }

  dbTest("five wrong passwords are 401s; the sixth attempt is RateLimited with the remaining seconds") { xa =>
    env(xa).flatMap { e =>
      for {
        first <- e.failTimes(5) // attempts at t0 .. t0+4s; clock now t0+5s
        sixth <- e.bad()
        rows <- e.rows(Ann)
      } yield {
        assertEquals(first, List.fill(5)(LoginResult.InvalidCredentials))
        assertEquals(sixth, LoginResult.RateLimited(895L)) // oldest failure at t0 leaves at t0+900s
        assertEquals(rows, 5L, "a blocked attempt records nothing")
      }
    }
  }

  dbTest("a correct password while blocked is RateLimited, creates no session and runs no hash") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(5)
        sessionsBefore <- e.sessions
        _ <- e.verifies.set(0)
        good <- e.good()
        bad <- e.bad()
        unknownKey <- e.good("nobody@example.org") // different key: not blocked
        verifies <- e.verifies.get
        sessionsAfter <- e.sessions
        rows <- e.rows(Ann)
      } yield {
        assertEquals(good, LoginResult.RateLimited(895L))
        assertEquals(bad, LoginResult.RateLimited(895L))
        assertEquals(unknownKey, LoginResult.InvalidCredentials)
        assertEquals(verifies, 1, "only the unrelated key's attempt was verified")
        assertEquals(sessionsAfter, sessionsBefore)
        assertEquals(rows, 5L)
      }
    }
  }

  dbTest("blocking never extends: repeated blocked attempts keep counting down to the same release time") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(5) // t0 + 5s
        a <- e.bad()
        _ <- e.clock.advance(Duration.ofSeconds(100))
        b <- e.bad()
      } yield {
        assertEquals(a, LoginResult.RateLimited(895L))
        assertEquals(b, LoginResult.RateLimited(795L))
      }
    }
  }

  dbTest("unblocked exactly when the oldest failure leaves the window") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(5) // failures at t0, +1, +2, +3, +4
        _ <- e.clock.set(t0.plus(Window).minusSeconds(1))
        justBefore <- e.good() // oldest (t0) still counts: 1 s left
        _ <- e.clock.set(t0.plus(Window).minusNanos(1000))
        micro <- e.good() // 1 microsecond left: Retry-After is clamped up to 1
        _ <- e.clock.set(t0.plus(Window))
        atBoundary <- e.good() // attempted_at == now - 15 min: not counted
        cleared <- e.rows(Ann)
      } yield {
        assertEquals(justBefore, LoginResult.RateLimited(1L))
        assertEquals(micro, LoginResult.RateLimited(1L))
        assert(atBoundary.isInstanceOf[LoginResult.LoggedIn], atBoundary.toString)
        assertEquals(cleared, 0L)
      }
    }
  }

  dbTest("after the oldest failure expires, a wrong attempt is a normal 401 and counts again") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(5)
        _ <- e.clock.set(t0.plus(Window)) // the t0 failure expires; four remain
        r <- e.bad()
        rows <- e.rows(Ann)
        next <- e.bad() // now five in the window again
        _ <- e.clock.advance(Duration.ofSeconds(1))
        released <- e.good() // the t0+1s failure leaves the window exactly now
      } yield {
        assertEquals(r, LoginResult.InvalidCredentials)
        assertEquals(rows, 5L)
        assertEquals(next, LoginResult.RateLimited(1L)) // oldest remaining failure (t0+1s) leaves at t0+901s
        assert(released.isInstanceOf[LoginResult.LoggedIn], released.toString)
      }
    }
  }

  dbTest("a successful login clears the key's failures, so the count restarts from zero") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(3)
        before <- e.rows(Ann)
        ok <- e.good()
        after <- e.rows(Ann)
        again <- e.failTimes(4) // would be blocked at the 5th had the old failures survived
        stillOpen <- e.good()
      } yield {
        assertEquals(before, 3L)
        assert(ok.isInstanceOf[LoginResult.LoggedIn])
        assertEquals(after, 0L)
        assertEquals(again, List.fill(4)(LoginResult.InvalidCredentials))
        assert(stillOpen.isInstanceOf[LoginResult.LoggedIn], stillOpen.toString)
      }
    }
  }

  dbTest("success after four failures succeeds and leaves no rows") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- e.failTimes(4)
        ok <- e.good()
        rows <- e.allRows
      } yield {
        assert(ok.isInstanceOf[LoginResult.LoggedIn], ok.toString)
        assertEquals(rows, 0L)
      }
    }
  }

  dbTest("a success clears only its own key") { xa =>
    env(xa, List(Ann, "bob@example.org")).flatMap { e =>
      for {
        _ <- e.failTimes(2)
        _ <- e.failTimes(2, "bob@example.org")
        _ <- e.good()
        ann <- e.rows(Ann)
        bob <- e.rows("bob@example.org")
      } yield assertEquals((ann, bob), (0L, 2L))
    }
  }

  dbTest("an unknown email is throttled identically, with the same Retry-After as a known one") { xa =>
    env(xa).flatMap { e =>
      for {
        known <- e.failTimes(5, Ann) *> e.good(Ann)
        _ <- e.clock.set(t0)
        unknown <- e.failTimes(5, "nobody@example.org") *> e.good("nobody@example.org")
        rows <- e.rows("nobody@example.org")
      } yield {
        assertEquals(known, LoginResult.RateLimited(895L))
        assertEquals(unknown, LoginResult.RateLimited(895L))
        assertEquals(rows, 5L)
      }
    }
  }

  dbTest("a deleted user's former email is throttled like any unknown email") { xa =>
    env(xa, List(Ann, "gone@example.org")).flatMap { e =>
      for {
        _ <- sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL,
                   status = 'deleted', deleted_at = $t0 WHERE email = 'gone@example.org'""".update.run.transact(xa)
        rs <- e.failTimes(5, "gone@example.org")
        blocked <- e.good("gone@example.org")
      } yield {
        assertEquals(rs, List.fill(5)(LoginResult.InvalidCredentials))
        assertEquals(blocked, LoginResult.RateLimited(895L))
      }
    }
  }

  dbTest("case and whitespace variants of one email share a key") { xa =>
    env(xa).flatMap { e =>
      val variants =
        List("ANN@example.org", "  ann@example.org", "Ann@Example.ORG\t", "ann@example.org", " ANN@EXAMPLE.ORG ")
      for {
        rs <- variants.traverse(v => e.bad(v) <* e.clock.advance(Duration.ofSeconds(1)))
        sixth <- e.good("\nann@EXAMPLE.org")
        keys <- sql"SELECT DISTINCT email_key FROM login_failure".query[String].to[List].transact(xa)
        rows <- e.allRows
      } yield {
        assertEquals(rs, List.fill(5)(LoginResult.InvalidCredentials))
        assertEquals(sixth, LoginResult.RateLimited(895L))
        assertEquals(keys, List(Ann))
        assertEquals(rows, 5L)
      }
    }
  }

  dbTest("empty, whitespace-only and over-long emails create no rows and still cost one verify") { xa =>
    env(xa).flatMap { e =>
      val long255 = "x" * 243 + "@example.org"
      val long254 = "x" * 242 + "@example.org"
      for {
        _ <- List(
          "",
          " ",
          "\t\n ",
          long255,
          "  " + long255 + "  ",
          "x" * 5000,
          "a@@b.org",
          "no-at-sign",
          "a@",
          "a b@example.org",
          "caf" + Character.toString(0xe9) + "@x.org",
          "a" + Character.toString(0) + "@x.org",
          "a" + Character.toString(9) + "b@x.org"
        ).traverse_(m =>
          List.fill(7)(()).traverse_(_ => e.good(m).map(r => assertEquals(r, LoginResult.InvalidCredentials)))
        )
        rows <- e.allRows
        verifies <- e.verifies.get
        // A valid 254-character address is recorded; 255 is not.
        _ <- e.bad(long254)
        rows254 <- e.rows(long254)
      } yield {
        assertEquals(rows, 0L)
        assertEquals(verifies, 13 * 7, "every attempt still runs one dummy verify")
        assertEquals(rows254, 1L)
      }
    }
  }

  dbTest("passwords over 1024 UTF-16 units are 401 without hashing or recording, even many times") { xa =>
    env(xa).flatMap { e =>
      for {
        rs <- List.fill(8)(()).traverse(_ => e.svc.logIn(Ann, "p" * 1025))
        atLimit <- e.svc.logIn(Ann, "p" * 1024) // exactly 1024 is a real attempt
        rows <- e.rows(Ann)
        verifies <- e.verifies.get
        ok <- e.good() // the long ones never counted against the key
      } yield {
        assertEquals(rs, List.fill(8)(LoginResult.InvalidCredentials))
        assertEquals(atLimit, LoginResult.InvalidCredentials)
        assertEquals(rows, 1L)
        assertEquals(verifies, 1)
        assert(ok.isInstanceOf[LoginResult.LoggedIn])
      }
    }
  }

  dbTest("pruning removes exactly the expired rows of every key, on any login") { xa =>
    env(xa).flatMap { e =>
      val now = t0.plus(Duration.ofHours(1))
      val cutoff = now.minus(Window)
      def put(key: String, at: Instant) =
        sql"INSERT INTO login_failure (email_key, attempted_at) VALUES ($key, $at)".update.run.transact(xa)
      for {
        _ <- e.clock.set(now)
        _ <- put("a@example.org", cutoff) // expired (== boundary)
        _ <- put("a@example.org", cutoff.plusNanos(1000)) // kept: 1 microsecond inside
        _ <- put("b@example.org", cutoff.minus(Duration.ofHours(5))) // expired
        _ <- put("b@example.org", now.minusSeconds(1)) // kept
        _ <- put("c@example.org", cutoff.minusNanos(1000)) // expired
        _ <- e.bad("zed@example.org") // any other key triggers the prune and adds its own row
        left <- sql"SELECT email_key, attempted_at FROM login_failure ORDER BY email_key, attempted_at"
          .query[(String, Instant)]
          .to[List]
          .transact(xa)
      } yield assertEquals(
        left,
        List(
          ("a@example.org", cutoff.plusNanos(1000)),
          ("b@example.org", now.minusSeconds(1)),
          ("zed@example.org", now)
        )
      )
    }
  }

  dbTest("a blocked attempt prunes too, and rows older than the window do not count towards blocking") { xa =>
    env(xa).flatMap { e =>
      val now = t0.plus(Duration.ofHours(2))
      for {
        _ <- List
          .tabulate(5)(i => t0.plusSeconds(i.toLong))
          .traverse_(at =>
            sql"INSERT INTO login_failure (email_key, attempted_at) VALUES ($Ann, $at)".update.run.transact(xa)
          )
        _ <- e.clock.set(now)
        r <- e.good() // five stale rows: not blocked
        rows <- e.allRows
      } yield {
        assert(r.isInstanceOf[LoginResult.LoggedIn], r.toString)
        assertEquals(rows, 0L)
      }
    }
  }

  dbTest("a rehash-on-login success also clears the failures") { xa =>
    for {
      c <- clock()
      fast <- hasher(Argon2Params.Fast)
      prod <- hasher(Argon2Params.Production)
      fastSvc <- service(xa, c, fast)
      prodSvc <- service(xa, c, prod)
      _ <- signUp(xa, c, fastSvc)
      _ <- prodSvc.logIn(Ann, Bad)
      _ <- prodSvc.logIn(Ann, Bad)
      ok <- prodSvc.logIn(Ann, Pw)
      rows <- sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
    } yield {
      assert(ok.isInstanceOf[LoginResult.LoggedIn], ok.toString)
      assertEquals(rows, 0L)
    }
  }
}

private[accounts] final case class Env(
    xa: Transactor[IO],
    clock: TestClock,
    svc: AccountService[IO],
    verifies: Ref[IO, Int]
) {
  def rows(key: String): IO[Long] =
    sql"SELECT count(*) FROM login_failure WHERE email_key = $key".query[Long].unique.transact(xa)
  val allRows: IO[Long] = sql"SELECT count(*) FROM login_failure".query[Long].unique.transact(xa)
  val sessions: IO[Long] = sql"SELECT count(*) FROM session".query[Long].unique.transact(xa)
  def bad(email: String = Ann): IO[LoginResult] = svc.logIn(email, Bad)
  def good(email: String = Ann): IO[LoginResult] = svc.logIn(email, Pw)

  /** n wrong attempts, one second apart starting at the current time; leaves the clock at the last attempt. */
  def failTimes(n: Int, email: String = Ann): IO[List[LoginResult]] =
    List.fill(n)(()).traverse(_ => bad(email) <* clock.advance(Duration.ofSeconds(1)))
}

private[accounts] object LoginThrottleFlowSuite {
  val Bad = "wrong password here"
  val Ann = "ann@example.org"
  val Window: Duration = Duration.ofMinutes(15)
}
