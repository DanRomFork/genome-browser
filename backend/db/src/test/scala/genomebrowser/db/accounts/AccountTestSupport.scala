package genomebrowser.db.accounts

import cats.effect.{IO, Ref}
import doobie.*
import genomebrowser.domain.accounts.*

import java.security.MessageDigest
import java.time.{Duration, Instant}

object AccountTestSupport {
  val t0: Instant = Instant.parse("2026-12-06T10:00:00Z")
  val Pw = "correct horse battery"

  /** A controllable clock. */
  final class TestClock(ref: Ref[IO, Instant]) {
    val now: IO[Instant] = ref.get
    def set(i: Instant): IO[Unit] = ref.set(i)
    def advance(d: Duration): IO[Unit] = ref.update(_.plus(d))
  }
  def clock(start: Instant = t0): IO[TestClock] = Ref.of[IO, Instant](start).map(new TestClock(_))

  def hasher(params: Argon2Params = Argon2Params.Fast): IO[PasswordHasher[IO]] =
    Argon2PasswordHasher.create[IO](params)

  /** Decorates a hasher and counts `verify` calls. */
  def counting(inner: PasswordHasher[IO]): IO[(PasswordHasher[IO], Ref[IO, Int])] =
    Ref.of[IO, Int](0).map { calls =>
      val h = new PasswordHasher[IO] {
        def hash(password: NewPassword): IO[PasswordHash] = inner.hash(password)
        def verify(password: Password, hash: PasswordHash): IO[Boolean] =
          calls.update(_ + 1) *> inner.verify(password, hash)
        def needsRehash(hash: PasswordHash): Boolean = inner.needsRehash(hash)
      }
      (h, calls)
    }

  def email(raw: String): EmailAddress = EmailAddress.from(raw).fold(e => sys.error(e.message), identity)

  def invite(xa: Transactor[IO], clock: TestClock, address: String): IO[SecretToken] =
    AdminAccounts.database(xa, clock.now).createInvite(email(address)).map {
      case InviteResult.Issued(i)  => i.token
      case InviteResult.EmailInUse => sys.error(s"email in use: $address")
    }

  def newAccount(token: SecretToken, address: String, name: String = "Ann", password: String = Pw): NewAccount =
    NewAccount
      .from(token.value, address, name, password, acceptTerms = true)
      .fold(es => sys.error(es.map(_.message).mkString("; ")), identity)

  /** Invite plus sign-up, returning the new user and the session created by sign-up. */
  def signUp(
      xa: Transactor[IO],
      clock: TestClock,
      svc: AccountService[IO],
      address: String = "ann@example.org",
      name: String = "Ann",
      password: String = Pw
  ): IO[(User, SecretToken)] =
    for {
      token <- invite(xa, clock, address)
      res <- svc.signUp(newAccount(token, address, name, password))
    } yield res match {
      case SignUpResult.SignedUp(u, s) => (u, s)
      case other                       => sys.error(s"sign-up failed: $other")
    }

  def service(xa: Transactor[IO], clock: TestClock, h: PasswordHasher[IO]): IO[AccountService[IO]] =
    AccountService.database[IO](xa, h, clock.now)

  def sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8")).map(b => f"${b & 0xff}%02x").mkString

  def count(sql: String): ConnectionIO[Long] = Fragment.const(sql).query[Long].unique
}
