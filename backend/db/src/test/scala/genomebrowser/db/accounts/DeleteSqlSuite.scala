package genomebrowser.db.accounts

import cats.effect.IO
import doobie.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant

/** The B3.5 statements, checked against the real schema. */
class DeleteSqlSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  import AccountSql.*

  private val t = Instant.parse("2026-12-06T10:00:00Z")

  test("deleteResetsOf")(check(deleteResetsOf(1L)))
  test("deleteInvitesFor")(check(deleteInvitesFor(1L, "ann@example.org")))
  test("anonymiseUser")(check(anonymiseUser(1L, t)))
}
