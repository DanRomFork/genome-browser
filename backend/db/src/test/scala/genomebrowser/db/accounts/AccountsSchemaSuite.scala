package genomebrowser.db.accounts

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.EmailAddress
import genomebrowser.testkit.DatabaseSuite

import java.sql.SQLException
import scala.util.Random

class AccountsSchemaSuite extends DatabaseSuite {
  private val Check = "23514"
  private val Unique = "23505"
  private val ForeignKey = "23503"
  private val NotNull = "23502"

  private val T = "timestamptz '2026-01-01 00:00:00+00'"
  private val T2 = "timestamptz '2026-01-02 00:00:00+00'"
  private val Hash = "'$argon2id$v=19$m=16,t=1,p=1$c2FsdA$aGFzaA'"
  private def bytes(n: Int): String = s"decode('${"ab" * n}', 'hex')"

  private def run(sql: String): ConnectionIO[Int] = Fragment.const(sql).update.run
  private def ints(sql: String): ConnectionIO[Long] = Fragment.const(sql).query[Long].unique

  private def active(email: String = "a@example.org", name: String = "Ann"): String =
    s"INSERT INTO app_user (email, display_name, password_hash, status, terms_version, terms_accepted_at, created_at) VALUES ('$email', '$name', $Hash, 'active', 'v1', $T, $T)"

  private val deleted =
    s"INSERT INTO app_user (status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('deleted', 'v1', $T, $T, $T2)"

  private def insertActive(xa: Transactor[IO], email: String = "a@example.org"): IO[Long] =
    (run(active(email)) *> ints("SELECT max(id) FROM app_user")).transact(xa)

  private def rejects(xa: Transactor[IO], state: String)(sql: String): IO[Unit] =
    run(sql).transact(xa).attempt.map {
      case Left(e: SQLException) => assertEquals(e.getSQLState, state, s"for: $sql -> ${e.getMessage}")
      case Left(e)               => fail(s"unexpected $e")
      case Right(_)              => fail(s"expected SQLState $state for: $sql")
    }

  private def accepts(xa: Transactor[IO])(sql: String): IO[Unit] = run(sql).transact(xa).void

  // ---- app_user ----

  dbTest("active user and deleted user insert") { xa =>
    accepts(xa)(active()) *> accepts(xa)(deleted)
  }

  dbTest("two deleted users (NULL emails) allowed") { xa =>
    accepts(xa)(deleted) *> accepts(xa)(deleted) *> ints("SELECT count(*) FROM app_user")
      .transact(xa)
      .map(assertEquals(_, 2L))
  }

  dbTest("duplicate email among active users rejected") { xa =>
    accepts(xa)(active("a@example.org")) *> rejects(xa, Unique)(active("a@example.org", "Bob"))
  }

  dbTest("emails differing only by case cannot exist: uppercase is rejected by the CHECK") { xa =>
    rejects(xa, Check)(active("A@example.org"))
  }

  dbTest("invalid emails rejected") { xa =>
    List(
      "a",
      "@b",
      "a@",
      "a@@b",
      "a@b@c",
      "a b@c",
      "a@b c",
      "é@b.org",
      "a@b.org\n",
      "ab",
      "A@B",
      s"${"a" * 127}@${"b" * 127}"
    )
      .foldLeft(IO.unit)((acc, e) => acc *> rejects(xa, Check)(active(e.replace("\n", "' || chr(10) || '"))))
  }

  dbTest("email length bounds 3 and 254 accepted") { xa =>
    accepts(xa)(active("a@b")) *> accepts(xa)(active("a" * 126 + "@" + "b" * 127))
  }

  dbTest("deleted row with an email rejected") { xa =>
    rejects(xa, Check)(
      s"INSERT INTO app_user (email, status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('a@b', 'deleted', 'v1', $T, $T, $T2)"
    )
  }

  dbTest("deleted row with a display name or hash rejected") { xa =>
    rejects(xa, Check)(
      s"INSERT INTO app_user (display_name, status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('x', 'deleted', 'v1', $T, $T, $T2)"
    ) *> rejects(xa, Check)(
      s"INSERT INTO app_user (password_hash, status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ($Hash, 'deleted', 'v1', $T, $T, $T2)"
    )
  }

  dbTest("deleted row without deleted_at rejected; active with deleted_at rejected") { xa =>
    rejects(xa, Check)(
      s"INSERT INTO app_user (status, terms_version, terms_accepted_at, created_at) VALUES ('deleted', 'v1', $T, $T)"
    ) *> rejects(xa, Check)(
      s"INSERT INTO app_user (email, display_name, password_hash, status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('a@b', 'x', $Hash, 'active', 'v1', $T, $T, $T2)"
    )
  }

  dbTest("active row missing any personal field rejected") { xa =>
    val base = "status, terms_version, terms_accepted_at, created_at"
    val tail = s"'active', 'v1', $T, $T"
    rejects(xa, Check)(s"INSERT INTO app_user (display_name, password_hash, $base) VALUES ('x', $Hash, $tail)") *>
      rejects(xa, Check)(s"INSERT INTO app_user (email, password_hash, $base) VALUES ('a@b', $Hash, $tail)") *>
      rejects(xa, Check)(s"INSERT INTO app_user (email, display_name, $base) VALUES ('a@b', 'x', $tail)")
  }

  dbTest("non-argon2 hash rejected") { xa =>
    rejects(xa, Check)(active().replace(Hash, "'$2a$10$abcdef'")) *>
      rejects(xa, Check)(active().replace(Hash, "''")) *>
      rejects(xa, Check)(active().replace(Hash, "'x$argon2id$y'"))
  }

  dbTest("display name length 1..60 enforced") { xa =>
    rejects(xa, Check)(active(name = "")) *> rejects(xa, Check)(active(name = "x" * 61)) *>
      accepts(xa)(active(name = "x" * 60))
  }

  dbTest("status must be active or deleted, terms_version 1..50, required columns not null") { xa =>
    rejects(xa, Check)(active().replace("'active'", "'banned'")) *>
      rejects(xa, Check)(active().replace("'v1'", "''")) *>
      rejects(xa, Check)(active().replace("'v1'", s"'${"v" * 51}'")) *>
      accepts(xa)(active().replace("'v1'", s"'${"v" * 50}'")) *>
      rejects(xa, NotNull)(
        s"INSERT INTO app_user (email, display_name, password_hash, status, terms_version, created_at) VALUES ('b@b', 'x', $Hash, 'active', 'v1', $T)"
      ) *>
      rejects(xa, NotNull)(
        s"INSERT INTO app_user (email, display_name, password_hash, status, terms_accepted_at, terms_version) VALUES ('b@b', 'x', $Hash, 'active', $T, 'v1')"
      )
  }

  dbTest("anonymising an active user in place is allowed; half anonymising is not") { xa =>
    insertActive(xa).flatMap { id =>
      rejects(xa, Check)(s"UPDATE app_user SET email = NULL WHERE id = $id") *>
        rejects(xa, Check)(s"UPDATE app_user SET status = 'deleted', deleted_at = $T2 WHERE id = $id") *>
        accepts(xa)(
          s"UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL, status = 'deleted', deleted_at = $T2 WHERE id = $id"
        )
    }
  }

  private def insertDeleted(xa: Transactor[IO]): IO[Long] =
    (run(deleted) *> ints("SELECT max(id) FROM app_user")).transact(xa)

  // The error code of the deleted-row trigger is not part of the contract; any SQL error will do.
  private def rejectsAny(xa: Transactor[IO])(sql: String): IO[Unit] =
    run(sql).transact(xa).attempt.map {
      case Left(_: SQLException) => ()
      case Left(e)               => fail(s"unexpected $e")
      case Right(_)              => fail(s"expected the update to be rejected: $sql")
    }

  dbTest("a deleted user cannot be reactivated, even with all personal fields") { xa =>
    insertDeleted(xa).flatMap { id =>
      rejectsAny(xa)(
        s"UPDATE app_user SET email = 'a@b', display_name = 'x', password_hash = $Hash, status = 'active', deleted_at = NULL WHERE id = $id"
      ) *> ints(s"SELECT count(*) FROM app_user WHERE id = $id AND status = 'deleted'")
        .transact(xa)
        .map(assertEquals(_, 1L))
    }
  }

  dbTest("any other update of a deleted row is rejected") { xa =>
    insertDeleted(xa).flatMap { id =>
      List(
        s"UPDATE app_user SET terms_version = 'v2' WHERE id = $id",
        s"UPDATE app_user SET terms_accepted_at = $T2 WHERE id = $id",
        s"UPDATE app_user SET deleted_at = $T WHERE id = $id",
        s"UPDATE app_user SET created_at = $T2 WHERE id = $id"
      ).foldLeft(IO.unit)((acc, sql) => acc *> rejectsAny(xa)(sql)) *>
        // a no-op update changes nothing and is allowed
        accepts(xa)(s"UPDATE app_user SET status = 'deleted' WHERE id = $id")
    }
  }

  dbTest("deleted_at before created_at is rejected") { xa =>
    rejects(xa, Check)(
      s"INSERT INTO app_user (status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('deleted', 'v1', $T, $T2, $T)"
    ) *> accepts(xa)(
      s"INSERT INTO app_user (status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES ('deleted', 'v1', $T, $T, $T)"
    ) *> insertActive(xa).flatMap { id =>
      rejects(xa, Check)(
        s"UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL, status = 'deleted', deleted_at = timestamptz '2025-12-31 00:00:00+00' WHERE id = $id"
      )
    }
  }

  dbTest("identity ids are never supplied by clients and are increasing") { xa =>
    rejects(xa, "428C9")(
      s"INSERT INTO app_user (id, status, terms_version, terms_accepted_at, created_at, deleted_at) VALUES (1, 'deleted', 'v1', $T, $T, $T2)"
    ) *> (run(deleted) *> run(deleted) *> ints("SELECT max(id) - min(id) FROM app_user"))
      .transact(xa)
      .map(assertEquals(_, 1L))
  }

  dbTest("a deleted user's former email is reusable") { xa =>
    insertActive(xa, "x@y").flatMap { id =>
      run(
        s"UPDATE app_user SET email = NULL, display_name = NULL, password_hash = NULL, status = 'deleted', deleted_at = $T2 WHERE id = $id"
      )
        .transact(xa) *> accepts(xa)(active("x@y"))
    }
  }

  // ---- session ----

  private def session(
      user: Long,
      idHash: String = bytes(32),
      created: String = T,
      used: String = T,
      expires: String = T2
  ) =
    s"INSERT INTO session (id_hash, user_id, created_at, last_used_at, expires_at) VALUES ($idHash, $user, $created, $used, $expires)"

  dbTest("session: valid insert; id_hash must be exactly 32 bytes; duplicate id rejected") { xa =>
    insertActive(xa).flatMap { u =>
      accepts(xa)(session(u)) *>
        rejects(xa, Unique)(session(u)) *>
        rejects(xa, Check)(session(u, bytes(31))) *>
        rejects(xa, Check)(session(u, bytes(33))) *>
        rejects(xa, Check)(session(u, "'\\x'::bytea"))
    }
  }

  dbTest("session: time ordering CHECK and user FK") { xa =>
    insertActive(xa).flatMap { u =>
      rejects(xa, Check)(session(u, created = T2, used = T, expires = T2)) *>
        rejects(xa, Check)(session(u, created = T, used = T2, expires = T2)) *>
        rejects(xa, Check)(session(u, created = T, used = T, expires = T)) *>
        accepts(xa)(session(u, created = T, used = T, expires = T2)) *>
        rejects(xa, ForeignKey)(session(-1, bytes(32).replace("ab", "cd")))
    }
  }

  dbTest("deleting a user with sessions is restricted") { xa =>
    insertActive(xa).flatMap { u =>
      accepts(xa)(session(u)) *> rejects(xa, ForeignKey)(s"DELETE FROM app_user WHERE id = $u")
    }
  }

  // ---- invite ----

  private def invite(
      hash: String = bytes(32),
      email: String = "a@b",
      used: String = "NULL",
      by: String = "NULL",
      created: String = T,
      expires: String = T2
  ) =
    s"INSERT INTO invite (token_hash, email, created_at, expires_at, used_at, used_by) VALUES ($hash, '$email', $created, $expires, $used, $by)"

  dbTest("invite: token_hash length 32, unique, not null; email valid; expiry after creation") { xa =>
    accepts(xa)(invite()) *>
      rejects(xa, Unique)(invite()) *>
      rejects(xa, Check)(invite(bytes(31))) *>
      rejects(xa, Check)(invite(bytes(33).replace("ab", "ef"))) *>
      rejects(xa, Check)(invite(bytes(32).replace("ab", "01"), email = "Bad@b")) *>
      rejects(xa, Check)(invite(bytes(32).replace("ab", "02"), email = "nope")) *>
      rejects(xa, Check)(invite(bytes(32).replace("ab", "03"), created = T2, expires = T2)) *>
      rejects(xa, NotNull)(
        s"INSERT INTO invite (email, created_at, expires_at) VALUES ('a@b', $T, $T2)"
      )
  }

  dbTest("invite: used_at and used_by both or neither; used_by FK") { xa =>
    insertActive(xa).flatMap { u =>
      rejects(xa, Check)(invite(used = T)) *>
        rejects(xa, Check)(invite(by = u.toString)) *>
        accepts(xa)(invite(used = T, by = u.toString)) *>
        rejects(xa, ForeignKey)(invite(bytes(32).replace("ab", "01"), used = T, by = "-5")) *>
        rejects(xa, ForeignKey)(s"DELETE FROM app_user WHERE id = $u")
    }
  }

  // ---- password_reset ----

  private def reset(hash: String = bytes(32), user: Long, created: String = T, expires: String = T2) =
    s"INSERT INTO password_reset (token_hash, user_id, created_at, expires_at) VALUES ($hash, $user, $created, $expires)"

  dbTest("password_reset: length, unique, FK, expiry ordering, restrict") { xa =>
    insertActive(xa).flatMap { u =>
      accepts(xa)(reset(user = u)) *>
        rejects(xa, Unique)(reset(user = u)) *>
        rejects(xa, Check)(reset(bytes(31), u)) *>
        rejects(xa, Check)(reset(bytes(33).replace("ab", "ef"), u)) *>
        rejects(xa, Check)(reset(bytes(32).replace("ab", "01"), u, created = T2, expires = T)) *>
        rejects(xa, ForeignKey)(reset(bytes(32).replace("ab", "02"), -1)) *>
        rejects(xa, ForeignKey)(s"DELETE FROM app_user WHERE id = $u")
    }
  }

  dbTest("token hash uniqueness is per table: same digest allowed in different tables") { xa =>
    insertActive(xa).flatMap { u =>
      accepts(xa)(invite()) *> accepts(xa)(reset(user = u)) *> accepts(xa)(session(u))
    }
  }

  // ---- login_failure ----

  dbTest("login_failure: email_key 1..320 chars; any text; attempted_at required") { xa =>
    val ins = (k: String) => s"INSERT INTO login_failure (email_key, attempted_at) VALUES ('$k', $T)"
    accepts(xa)(ins("x" * 320)) *> rejects(xa, Check)(ins("x" * 321)) *> accepts(xa)(ins("not an email é")) *>
      rejects(xa, Check)(ins("")) *>
      rejects(xa, NotNull)("INSERT INTO login_failure (email_key) VALUES ('a')") *>
      rejects(xa, NotNull)(s"INSERT INTO login_failure (attempted_at) VALUES ($T)") *>
      accepts(xa)(ins("x" * 320)) // repeats allowed
  }

  dbTest("login_failure has no FK to users (unknown emails are recorded)") { xa =>
    ints("SELECT count(*) FROM pg_constraint WHERE conrelid = 'login_failure'::regclass AND contype = 'f'")
      .transact(xa)
      .map(assertEquals(_, 0L))
  }

  // ---- structural ----

  dbTest("no column in the accounts tables defaults to now()") { xa =>
    sql"""SELECT count(*) FROM information_schema.columns
          WHERE table_schema = 'public' AND table_name IN ('app_user','session','invite','password_reset','login_failure')
            AND column_default ILIKE '%now()%'""".query[Long].unique.transact(xa).map(assertEquals(_, 0L))
  }

  dbTest("expected indexes exist") { xa =>
    sql"SELECT indexname FROM pg_indexes WHERE schemaname = 'public'".query[String].to[Set].transact(xa).map { names =>
      List(
        "session_user_id",
        "session_expires_at",
        "invite_email",
        "invite_used_by",
        "password_reset_user_id",
        "login_failure_email_key",
        "login_failure_attempted_at"
      ).foreach(n => assert(names(n), s"missing index $n"))
    }
  }

  // ---- email regex equivalence ----

  private def emailAgrees(xa: Transactor[IO], inputs: List[String]): IO[Unit] =
    inputs.foldLeft(IO.unit) { (acc, s) =>
      acc *> sql"SELECT account_valid_email($s)".query[Boolean].unique.transact(xa).map { sqlSays =>
        val domainSays = EmailAddress.from(s).exists(_.value == s)
        assertEquals(sqlSays, domainSays, s"disagreement on ${s.map(c => f"\\u${c.toInt}%04x").mkString}")
      }
    }

  dbTest("account_valid_email agrees with EmailAddress on edge cases") { xa =>
    emailAgrees(
      xa,
      List(
        "",
        "a",
        "ab",
        "a@b",
        "@",
        "@@",
        "a@@b",
        "a@b@c",
        "A@b",
        "a@B",
        " a@b",
        "a@b ",
        "a b@c",
        "é@b",
        "a@日本",
        "a@b\n",
        "a\n@b",
        "a\t@b",
        "x[y]{}~^_`|\\@z.org",
        "a+b!#$%&'*-/=?@z",
        "a@b" + "\u007f",
        "🧬@b",
        "a" * 126 + "@" + "b" * 127,
        "a" * 127 + "@" + "b" * 127,
        "İ@x",
        "a@b.ORG",
        "@a",
        "a@",
        "a@b.c",
        ":@;",
        "<@>",
        "@:@"
      )
    )
  }

  dbTest("account_valid_email agrees with EmailAddress on random strings") { xa =>
    val rnd = new Random(20261206L)
    val alphabet: Vector[String] =
      "abcXYZ019@@@@.-_ !~`[]{}\\^|?>=<;:/+*()'\"#$%&,\t\n\r\u007f\u0080é日İ🧬"
        .codePoints()
        .toArray
        .toVector
        .map(cp => new String(Character.toChars(cp)))
    val inputs = List.fill(2000) {
      val n = rnd.nextInt(12)
      Vector.fill(n)(alphabet(rnd.nextInt(alphabet.size))).mkString
    }
    emailAgrees(xa, inputs)
  }

  dbTest("account_valid_email agrees on every single ASCII character in local and domain position") { xa =>
    emailAgrees(
      xa,
      (1 to 127).toList.flatMap { c =>
        val ch = c.toChar.toString
        List(s"${ch}@b", s"a@$ch", s"a${ch}b@c", s"a@@$ch")
      }
    )
  }
}
