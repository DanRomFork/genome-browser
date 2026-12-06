package genomebrowser.db.accounts

import cats.effect.IO
import doobie.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant

/** Every statement in AccountSql is checked against the real schema (types and nullability). */
class AccountSqlSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  import AccountSql.*

  private val bytes = Array.fill[Byte](32)(1)
  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("insertUser")(check(insertUser("a@example.org", "Ann", "$argon2id$x", "v1", t)))
  test("activeUserByEmail")(check(activeUserByEmail("a@example.org")))
  test("emailInUse")(check(emailInUse("a@example.org")))
  test("rehashPassword")(check(rehashPassword(1L, "$argon2id$old", "$argon2id$new")))
  test("insertInvite")(check(insertInvite(bytes, "a@example.org", t, t)))
  test("lockInvite")(check(lockInvite(bytes)))
  test("markInviteUsed")(check(markInviteUsed(1L, t, 1L)))
  test("insertSession")(check(insertSession(bytes, 1L, t, t)))
  test("sessionUser")(check(sessionUser(bytes, t)))
  test("touchSession")(check(touchSession(bytes, t, t)))
  test("deleteSession")(check(deleteSession(bytes)))
  test("deleteExpiredSessions")(check(deleteExpiredSessions(t)))
  test("lockLoginKey")(check(lockLoginKey("a@example.org")))
  test("pruneLoginFailures")(check(pruneLoginFailures(t)))
  test("loginFailuresSince")(check(loginFailuresSince("a@example.org", t)))
  test("insertLoginFailure")(check(insertLoginFailure("a@example.org", t)))
  test("clearLoginFailures")(check(clearLoginFailures("a@example.org")))
}
