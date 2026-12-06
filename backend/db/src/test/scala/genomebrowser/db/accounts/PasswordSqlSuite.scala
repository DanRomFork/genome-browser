package genomebrowser.db.accounts

import cats.effect.IO
import doobie.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant

/** The B3.4 statements, checked against the real schema (types and nullability). */
class PasswordSqlSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  import AccountSql.*

  private val bytes = Array.fill[Byte](32)(1)
  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("lockActiveUserById")(check(lockActiveUserById(1L)))
  test("updatePasswordHash")(check(updatePasswordHash(1L, "$argon2id$x")))
  test("lockActiveUserHash")(check(lockActiveUserHash(1L)))
  test("resetOwner")(check(resetOwner(bytes)))
  test("sessionExists")(check(sessionExists(bytes, 1L)))
  test("lockReset")(check(lockReset(bytes)))
  test("markResetUsed")(check(markResetUsed(1L, t)))
  test("deleteSessionsOf")(check(deleteSessionsOf(1L)))
  test("deleteOtherSessions")(check(deleteOtherSessions(1L, bytes)))
  test("deleteUnusedResets")(check(deleteUnusedResets(1L)))
}
