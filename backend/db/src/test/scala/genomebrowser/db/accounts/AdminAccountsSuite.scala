package genomebrowser.db.accounts

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import doobie.munit.analysisspec.IOChecker
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.testkit.DatabaseSuite

import java.time.{Duration, Instant}

class AdminAccountsSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor

  private val bytes = Array.fill[Byte](32)(1)
  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("check deleteUnusedResets")(check(AccountSql.deleteUnusedResets(1L)))
  test("check insertReset")(check(AccountSql.insertReset(bytes, 1L, t, t)))
  test("check lockActiveUserByEmail")(check(AccountSql.lockActiveUserByEmail("a@example.org")))
  test("check listUsers")(check(AccountSql.listUsers))

  private case class Env(xa: Transactor[IO], clock: TestClock, admin: AdminAccounts[IO], accounts: AccountService[IO])

  private def env(xa: Transactor[IO]): IO[Env] =
    for {
      c <- clock()
      h <- hasher()
      a <- service(xa, c, h)
    } yield Env(xa, c, AdminAccounts.database(xa, c.now), a)

  private def issued(r: ResetLinkResult): IssuedToken = r match {
    case ResetLinkResult.Issued(i) => i
    case other                     => fail(s"expected Issued, got $other")
  }

  private case class ResetRow(hash: Vector[Byte], userId: Long, createdAt: Instant, expiresAt: Instant, used: Boolean)
  private def resets(xa: Transactor[IO]): IO[List[ResetRow]] =
    sql"SELECT token_hash, user_id, created_at, expires_at, used_at IS NOT NULL FROM password_reset ORDER BY id"
      .query[(Array[Byte], Long, Instant, Instant, Boolean)]
      .to[List]
      .transact(xa)
      .map(_.map { case (h, u, c, e, used) => ResetRow(h.toVector, u, c, e, used) })

  private def deleteUser(xa: Transactor[IO], id: Long): IO[Unit] =
    sql"""DELETE FROM session WHERE user_id = $id""".update.run.transact(xa).void *>
      sql"""UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL, status = 'deleted',
            deleted_at = ${t} WHERE id = $id""".update.run.transact(xa).void

  dbTest("createResetLink for an unknown email is NoSuchUser and writes nothing") { xa =>
    env(xa).flatMap { e =>
      for {
        r <- e.admin.createResetLink(email("nobody@example.org"))
        rows <- resets(xa)
      } yield {
        assertEquals(r, ResetLinkResult.NoSuchUser)
        assertEquals(rows, Nil)
      }
    }
  }

  dbTest("createResetLink for a deleted user's former email is NoSuchUser") { xa =>
    env(xa).flatMap { e =>
      for {
        uS <- signUp(xa, e.clock, e.accounts, "gone@example.org")
        u = uS._1
        _ <- deleteUser(xa, u.id.value)
        r <- e.admin.createResetLink(email("gone@example.org"))
        rows <- resets(xa)
      } yield {
        assertEquals(r, ResetLinkResult.NoSuchUser)
        assertEquals(rows, Nil)
      }
    }
  }

  dbTest("createResetLink stores only the SHA-256 and expires in 7 days by the injected clock") { xa =>
    env(xa).flatMap { e =>
      for {
        uS <- signUp(xa, e.clock, e.accounts, "ann@example.org")
        u = uS._1
        _ <- e.clock.advance(Duration.ofHours(5))
        at <- e.clock.now
        r <- e.admin.createResetLink(email("ann@example.org")).map(issued)
        rows <- resets(xa)
        raw <-
          // bytea substring search: a text conversion fails on a hash containing a 0x00 byte (about 12% of hashes)
          sql"SELECT count(*) FROM password_reset WHERE position(${r.token.value.getBytes("UTF-8")}::bytea in token_hash) > 0"
            .query[Long]
            .unique
            .transact(xa)
        anywhere <- sql"""SELECT (SELECT count(*) FROM invite WHERE token_hash = ${r.token.value.getBytes("UTF-8")})
                          + (SELECT count(*) FROM session WHERE id_hash = ${r.token.value.getBytes("UTF-8")})"""
          .query[Long]
          .unique
          .transact(xa)
      } yield {
        assertEquals(r.token.value.length, 43)
        assertEquals(r.expiresAt, at.plus(Duration.ofDays(7)))
        assertEquals(rows.size, 1)
        val row = rows.head
        assertEquals(row.userId, u.id.value)
        assertEquals(row.hash.length, 32)
        assertEquals(row.hash.map(b => f"${b & 0xff}%02x").mkString, sha256Hex(r.token.value))
        assertEquals(row.createdAt, at)
        assertEquals(row.expiresAt, at.plus(Duration.ofDays(7)))
        assert(!row.used)
        assertEquals(raw, 0L)
        assertEquals(anywhere, 0L)
      }
    }
  }

  dbTest("createResetLink finds the account through the normalised email") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts, "ann@example.org")
        r <- e.admin.createResetLink(email("  ANN@Example.ORG "))
      } yield assert(r.isInstanceOf[ResetLinkResult.Issued])
    }
  }

  dbTest("a second reset link replaces the first unused one") { xa =>
    env(xa).flatMap { e =>
      for {
        _ <- signUp(xa, e.clock, e.accounts, "ann@example.org")
        first <- e.admin.createResetLink(email("ann@example.org")).map(issued)
        second <- e.admin.createResetLink(email("ann@example.org")).map(issued)
        rows <- resets(xa)
      } yield {
        assertNotEquals(first.token, second.token)
        assertEquals(rows.size, 1)
        assertEquals(rows.head.hash.map(b => f"${b & 0xff}%02x").mkString, sha256Hex(second.token.value))
      }
    }
  }

  dbTest("a used reset is kept when a new link is issued; other users' resets are untouched") { xa =>
    env(xa).flatMap { e =>
      for {
        annS <- signUp(xa, e.clock, e.accounts, "ann@example.org")
        ann = annS._1
        _ <- signUp(xa, e.clock, e.accounts, "bob@example.org", "Bob")
        _ <- e.admin.createResetLink(email("ann@example.org"))
        _ <- e.admin.createResetLink(email("bob@example.org"))
        _ <- sql"UPDATE password_reset SET used_at = ${t} WHERE user_id = ${ann.id.value}".update.run.transact(xa)
        _ <- e.admin.createResetLink(email("ann@example.org"))
        rows <- resets(xa)
      } yield {
        assertEquals(rows.size, 3)
        assertEquals(rows.count(r => r.userId == ann.id.value && r.used), 1)
        assertEquals(rows.count(r => r.userId == ann.id.value && !r.used), 1)
        assertEquals(rows.count(r => r.userId != ann.id.value), 1)
      }
    }
  }

  // ---- listUsers

  dbTest("listUsers orders by id and anonymises deleted users, with last_seen from sessions") { xa =>
    env(xa).flatMap { e =>
      for {
        annS <- signUp(xa, e.clock, e.accounts, "ann@example.org", "Ann")
        ann = annS._1
        annSession = annS._2
        bobS <- signUp(xa, e.clock, e.accounts, "bob@example.org", "Bob")
        bob = bobS._1
        cyS <- signUp(xa, e.clock, e.accounts, "cy@example.org", "Cy")
        cy = cyS._1
        _ <- e.clock.advance(Duration.ofDays(1))
        at <- e.clock.now
        // a second, later session for ann: last seen is the maximum
        _ <- sql"""UPDATE session SET last_used_at = ${at.plus(Duration.ofHours(2))},
                     expires_at = ${at.plus(Duration.ofDays(40))}
                   WHERE id_hash = ${annSession.hash.unsafeArray}""".update.run.transact(xa)
        _ <- sql"""INSERT INTO session (id_hash, user_id, created_at, last_used_at, expires_at)
                   VALUES (${Array.fill[Byte](32)(7)}, ${ann.id.value}, $t, ${at.minus(Duration.ofHours(1))}, ${at
            .plus(Duration.ofDays(2))})""".update.run.transact(xa)
        _ <- deleteUser(xa, bob.id.value)
        us <- e.admin.listUsers
      } yield {
        assertEquals(us.map(_.id), List(ann.id, bob.id, cy.id))
        assertEquals(us.map(_.status), List("active", "deleted", "active"))
        assertEquals(us(0).email, Some(email("ann@example.org")))
        assertEquals(us(0).displayName.map(_.value), Some("Ann"))
        assertEquals(us(0).lastSeenAt, Some(at.plus(Duration.ofHours(2))))
        assertEquals(us(0).createdAt, t)
        assertEquals(us(1).email, None)
        assertEquals(us(1).displayName, None)
        assertEquals(us(1).lastSeenAt, None)
        assertEquals(us(1).createdAt, t)
        assertEquals(us(2).lastSeenAt, Some(t))
      }
    }
  }

  dbTest("a user without any session has no last_seen") { xa =>
    env(xa).flatMap { e =>
      for {
        annS <- signUp(xa, e.clock, e.accounts)
        ann = annS._1
        _ <- sql"DELETE FROM session WHERE user_id = ${ann.id.value}".update.run.transact(xa)
        us <- e.admin.listUsers
      } yield assertEquals(us.map(_.lastSeenAt), List(None: Option[Instant]))
    }
  }
}
