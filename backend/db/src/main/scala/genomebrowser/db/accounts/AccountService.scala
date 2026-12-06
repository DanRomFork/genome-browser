package genomebrowser.db.accounts

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.*
import org.postgresql.util.PSQLException

import java.time.Instant

trait AccountService[F[_]] {

  /** The caller has validated the input; the invite is consumed only when the sign-up succeeds. */
  def signUp(account: NewAccount): F[SignUpResult]

  /** Takes the raw inputs so that any string, however malformed, is just invalid credentials. */
  def logIn(email: String, password: String): F[LoginResult]
}

object AccountService {
  private val UniqueViolation = "23505"
  private val EmailUniqueConstraint = "app_user_email_key"

  private def isEmailUniqueViolation(e: PSQLException): Boolean =
    e.getSQLState == UniqueViolation &&
      Option(e.getServerErrorMessage).flatMap(m => Option(m.getConstraint)).contains(EmailUniqueConstraint)

  /** Effectful because it makes the dummy hash that unknown emails are verified against. */
  def database[F[_]: Async](xa: Transactor[F], hasher: PasswordHasher[F], now: F[Instant]): F[AccountService[F]] =
    for {
      dummyToken <- SecretTokens.generate[F]
      dummyPassword <- NewPassword.from(dummyToken.value).leftMap(e => new IllegalStateException(e.message)).liftTo[F]
      dummy <- hasher.hash(dummyPassword)
    } yield new AccountService[F] {
      override def signUp(account: NewAccount): F[SignUpResult] =
        for {
          hash <- hasher.hash(account.password)
          session <- SecretTokens.generate[F]
          at <- now
          result <- createAccount(account, hash, session, at).transact(xa).recover {
            case e: PSQLException if isEmailUniqueViolation(e) => SignUpResult.EmailTaken
          }
        } yield result

      override def logIn(email: String, password: String): F[LoginResult] =
        Password.attempt(password) match {
          case None          => (LoginResult.InvalidCredentials: LoginResult).pure[F]
          case Some(attempt) =>
            // An address that can't be stored can't belong to an account, so it is never throttled or looked up.
            val key = EmailAddress.key(email)
            if (EmailAddress.from(email).isLeft)
              hasher.verify(attempt, dummy).as(LoginResult.InvalidCredentials)
            else
              now.flatMap(at => recordAttempt(key, at).transact(xa)).flatMap {
                case Left(retryAfter) => (LoginResult.RateLimited(retryAfter): LoginResult).pure[F]
                case Right(None)      => hasher.verify(attempt, dummy).as(LoginResult.InvalidCredentials)
                case Right(Some(row)) =>
                  val stored = row.passwordHash.flatMap(PasswordHash.from)
                  stored
                    .liftTo[F](new IllegalStateException(s"Stored user ${row.id} has an invalid password hash"))
                    .flatMap { hash =>
                      hasher.verify(attempt, hash).flatMap {
                        case false => (LoginResult.InvalidCredentials: LoginResult).pure[F]
                        case true  => startSession(key, row, attempt, hash)
                      }
                    }
              }
        }

      /** Records the attempt as a failure before the password is checked, so that parallel attempts are counted
        * strictly without holding a connection while hashing; a success clears it. Left: blocked, nothing recorded.
        */
      private def recordAttempt(key: String, at: Instant): ConnectionIO[Either[Long, Option[AccountSql.LoginRow]]] =
        for {
          _ <- AccountSql.lockLoginKey(key).unique
          _ <- AccountSql.pruneLoginFailures(at.minus(AccountPolicy.LoginWindow)).run
          failures <- AccountSql.loginFailuresSince(key, at.minus(AccountPolicy.LoginWindow)).to[List]
          result <- LoginThrottle.decide(failures, at) match {
            case Some(retryAfter) => (Left(retryAfter): Either[Long, Option[AccountSql.LoginRow]]).pure[ConnectionIO]
            case None             =>
              AccountSql.insertLoginFailure(key, at).run *>
                AccountSql.activeUserByEmail(key).option.map(Right(_))
          }
        } yield result

      private def startSession(
          key: String,
          row: AccountSql.LoginRow,
          attempt: Password,
          hash: PasswordHash
      ): F[LoginResult] =
        for {
          rehashed <-
            if (hasher.needsRehash(hash))
              NewPassword.from(attempt.value).toOption.traverse(hasher.hash)
            else none[PasswordHash].pure[F]
          session <- SecretTokens.generate[F]
          at <- now
          inserted <- (
            AccountSql.lockLoginKey(key).unique *>
              AccountSql.clearLoginFailures(key).run *>
              rehashed.traverse_(h => AccountSql.rehashPassword(row.id, hash.value, h.value).run) *>
              AccountSql.deleteExpiredSessions(at).run *>
              AccountSql
                .insertSession(session.hash.unsafeArray, row.id, at, at.plus(AccountPolicy.SessionIdleTimeout))
                .run
          ).transact(xa)
        } yield
          if (inserted == 1)
            LoginResult.LoggedIn(Accounts.user(row.id, row.email, row.displayName, row.createdAt), session)
          else LoginResult.InvalidCredentials
    }

  private def createAccount(
      account: NewAccount,
      hash: PasswordHash,
      session: SecretToken,
      at: Instant
  ): ConnectionIO[SignUpResult] =
    AccountSql.lockInvite(account.invite.hash.unsafeArray).option.flatMap {
      case Some(invite) if invite.usedAt.isEmpty && invite.expiresAt.isAfter(at) =>
        if (invite.email != account.email.value) (SignUpResult.EmailMismatch: SignUpResult).pure[ConnectionIO]
        else
          AccountSql.emailInUse(account.email.value).unique.flatMap {
            case true  => (SignUpResult.EmailTaken: SignUpResult).pure[ConnectionIO]
            case false =>
              for {
                id <- AccountSql
                  .insertUser(account.email.value, account.displayName.value, hash.value, Terms.CurrentVersion, at)
                  .withUniqueGeneratedKeys[Long]("id")
                _ <- AccountSql.markInviteUsed(invite.id, at, id).run
                _ <- AccountSql
                  .insertSession(session.hash.unsafeArray, id, at, at.plus(AccountPolicy.SessionIdleTimeout))
                  .run
              } yield SignUpResult.SignedUp(User(UserId(id), account.email, account.displayName, at), session)
          }
      case _ => (SignUpResult.InvalidInvite: SignUpResult).pure[ConnectionIO]
    }
}
