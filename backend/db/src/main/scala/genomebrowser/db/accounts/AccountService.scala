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

  /** A wrong current password counts toward the login limit for the user's email. Ends every other session. */
  def changePassword(who: AuthenticatedUser, current: String, next: NewPassword): F[ChangePasswordResult]

  /** Single-use token; ends every session of the user. */
  def resetPassword(token: SecretToken, next: NewPassword): F[ResetPasswordResult]

  /** Needs the current password (a wrong one counts toward the login limit). Anonymises the user and removes their
    * sessions, resets, invites and login failures.
    */
  def deleteAccount(who: AuthenticatedUser, password: String): F[DeleteAccountResult]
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

      override def changePassword(
          who: AuthenticatedUser,
          current: String,
          next: NewPassword
      ): F[ChangePasswordResult] = {
        val key = who.user.email.value
        now.flatMap(at => recordAttempt(key, at, countUnknown = false).transact(xa)).flatMap {
          case Left(retryAfter) => (ChangePasswordResult.RateLimited(retryAfter): ChangePasswordResult).pure[F]
          case Right(None)      => (ChangePasswordResult.NotSignedIn: ChangePasswordResult).pure[F]
          case Right(Some(row)) =>
            val stored = row.passwordHash.flatMap(PasswordHash.from)
            stored
              .liftTo[F](new IllegalStateException(s"Stored user ${row.id} has an invalid password hash"))
              .flatMap { hash =>
                val verified = Password.attempt(current).traverse(hasher.verify(_, hash)).map(_.contains(true))
                verified.flatMap {
                  case false => (ChangePasswordResult.WrongPassword: ChangePasswordResult).pure[F]
                  case true  =>
                    hasher.hash(next).flatMap { newHash =>
                      (
                        AccountSql.lockLoginKey(key).unique *>
                          AccountSql.clearLoginFailures(key).run *>
                          AccountSql.lockActiveUserHash(row.id).option.flatMap {
                            case None | Some(None) =>
                              (ChangePasswordResult.NotSignedIn: ChangePasswordResult).pure[ConnectionIO]
                            case Some(Some(storedNow)) =>
                              AccountSql.sessionExists(who.session.unsafeArray, row.id).unique.flatMap {
                                case false =>
                                  (ChangePasswordResult.NotSignedIn: ChangePasswordResult).pure[ConnectionIO]
                                // A reset or another change won while the current password was being checked.
                                case true if storedNow != hash.value =>
                                  (ChangePasswordResult.WrongPassword: ChangePasswordResult).pure[ConnectionIO]
                                case true =>
                                  AccountSql.updatePasswordHash(row.id, newHash.value).run *>
                                    AccountSql.deleteOtherSessions(row.id, who.session.unsafeArray).run *>
                                    AccountSql
                                      .deleteUnusedResets(row.id)
                                      .run
                                      .as(ChangePasswordResult.Changed: ChangePasswordResult)
                              }
                          }
                      ).transact(xa)
                    }
                }
              }
        }
      }

      override def deleteAccount(who: AuthenticatedUser, password: String): F[DeleteAccountResult] = {
        val key = who.user.email.value
        now.flatMap(at => recordAttempt(key, at, countUnknown = false).transact(xa)).flatMap {
          case Left(retryAfter) => (DeleteAccountResult.RateLimited(retryAfter): DeleteAccountResult).pure[F]
          case Right(None)      => (DeleteAccountResult.NotSignedIn: DeleteAccountResult).pure[F]
          case Right(Some(row)) =>
            val stored = row.passwordHash.flatMap(PasswordHash.from)
            stored
              .liftTo[F](new IllegalStateException(s"Stored user ${row.id} has an invalid password hash"))
              .flatMap { hash =>
                val verified = Password.attempt(password).traverse(hasher.verify(_, hash)).map(_.contains(true))
                verified.flatMap {
                  case false => (DeleteAccountResult.WrongPassword: DeleteAccountResult).pure[F]
                  case true  =>
                    now.flatMap { at =>
                      (
                        // Lock order: login key, user row, then the rest.
                        AccountSql.lockLoginKey(key).unique *>
                          AccountSql.lockActiveUserHash(row.id).option.flatMap {
                            case None | Some(None) =>
                              (DeleteAccountResult.NotSignedIn: DeleteAccountResult).pure[ConnectionIO]
                            case Some(Some(storedNow)) =>
                              AccountSql.sessionExists(who.session.unsafeArray, row.id).unique.flatMap {
                                case false =>
                                  (DeleteAccountResult.NotSignedIn: DeleteAccountResult).pure[ConnectionIO]
                                case true if storedNow != hash.value =>
                                  (DeleteAccountResult.WrongPassword: DeleteAccountResult).pure[ConnectionIO]
                                case true =>
                                  AccountSql.deleteSessionsOf(row.id).run *>
                                    AccountSql.deleteResetsOf(row.id).run *>
                                    AccountSql.deleteInvitesFor(row.id, key).run *>
                                    AccountSql.clearLoginFailures(key).run *>
                                    AccountSql
                                      .anonymiseUser(row.id, at)
                                      .run
                                      .as(DeleteAccountResult.Deleted: DeleteAccountResult)
                              }
                          }
                      ).transact(xa)
                    }
                }
              }
        }
      }

      override def resetPassword(token: SecretToken, next: NewPassword): F[ResetPasswordResult] =
        for {
          newHash <- hasher.hash(next)
          at <- now
          tokenHash = token.hash.unsafeArray
          result <- (
            // Lock order everywhere: login key, user row, reset row.
            AccountSql
              .resetOwner(tokenHash)
              .option
              .flatMap {
                case None => (ResetPasswordResult.InvalidToken: ResetPasswordResult).pure[ConnectionIO]
                case Some((userId, emailOpt)) =>
                  for {
                    email <- emailOpt.liftTo[ConnectionIO](
                      new IllegalStateException(s"Active user $userId has no email")
                    )
                    _ <- AccountSql.lockLoginKey(email).unique
                    active <- AccountSql.lockActiveUserById(userId).option
                    locked <- AccountSql.lockReset(tokenHash).option
                    result <- (active, locked) match {
                      case (Some(_), Some(reset))
                          if reset.userId == userId && reset.usedAt.isEmpty && reset.expiresAt.isAfter(at) =>
                        AccountSql.updatePasswordHash(userId, newHash.value).run *>
                          AccountSql.markResetUsed(reset.id, at).run *>
                          AccountSql.deleteUnusedResets(userId).run *>
                          AccountSql.deleteSessionsOf(userId).run *>
                          AccountSql
                            .clearLoginFailures(email)
                            .run
                            .as(ResetPasswordResult.Reset: ResetPasswordResult)
                      case _ => (ResetPasswordResult.InvalidToken: ResetPasswordResult).pure[ConnectionIO]
                    }
                  } yield result
              }
            )
            .transact(xa)
        } yield result

      /** Records the attempt as a failure before the password is checked, so that parallel attempts are counted
        * strictly without holding a connection while hashing; a success clears it. Left: blocked, nothing recorded;
        * countUnknown = false also records nothing when there is no such user.
        */
      private def recordAttempt(
          key: String,
          at: Instant,
          countUnknown: Boolean = true
      ): ConnectionIO[Either[Long, Option[AccountSql.LoginRow]]] =
        for {
          _ <- AccountSql.lockLoginKey(key).unique
          _ <- AccountSql.pruneLoginFailures(at.minus(AccountPolicy.LoginWindow)).run
          failures <- AccountSql.loginFailuresSince(key, at.minus(AccountPolicy.LoginWindow)).to[List]
          result <- LoginThrottle.decide(failures, at) match {
            case Some(retryAfter) => (Left(retryAfter): Either[Long, Option[AccountSql.LoginRow]]).pure[ConnectionIO]
            case None             =>
              AccountSql.activeUserByEmail(key).option.flatMap { user =>
                AccountSql.insertLoginFailure(key, at).run.whenA(user.isDefined || countUnknown).as(Right(user))
              }
          }
        } yield result

      /** The session is only created if the stored hash is still the one that was verified. If it changed (a concurrent
        * login's rehash, or a password change) the attempt is verified once against the current hash, so a rehash race
        * succeeds and a password change does not. The failure stays recorded either way.
        */
      private def startSession(
          key: String,
          row: AccountSql.LoginRow,
          attempt: Password,
          hash: PasswordHash,
          retried: Boolean = false
      ): F[LoginResult] =
        for {
          rehashed <-
            if (hasher.needsRehash(hash))
              NewPassword.from(attempt.value).toOption.traverse(hasher.hash)
            else none[PasswordHash].pure[F]
          session <- SecretTokens.generate[F]
          at <- now
          outcome <- (
            AccountSql.lockLoginKey(key).unique *>
              AccountSql.lockActiveUserHash(row.id).option.flatMap {
                case Some(Some(current)) if current == hash.value =>
                  AccountSql.clearLoginFailures(key).run *>
                    rehashed.traverse_(h => AccountSql.rehashPassword(row.id, hash.value, h.value).run) *>
                    AccountSql.deleteExpiredSessions(at).run *>
                    AccountSql
                      .insertSession(session.hash.unsafeArray, row.id, at, at.plus(AccountPolicy.SessionIdleTimeout))
                      .run
                      .map(Right(_): Either[Option[String], Int])
                case Some(current) => (Left(current): Either[Option[String], Int]).pure[ConnectionIO]
                case None          => (Right(0): Either[Option[String], Int]).pure[ConnectionIO]
              }
          ).transact(xa)
          result <- outcome match {
            case Right(1) =>
              (LoginResult.LoggedIn(
                Accounts.user(row.id, row.email, row.displayName, row.createdAt),
                session
              ): LoginResult)
                .pure[F]
            case Left(Some(current)) if !retried =>
              PasswordHash.from(current) match {
                case None          => (LoginResult.InvalidCredentials: LoginResult).pure[F]
                case Some(changed) =>
                  hasher.verify(attempt, changed).flatMap {
                    case true  => startSession(key, row, attempt, changed, retried = true)
                    case false => (LoginResult.InvalidCredentials: LoginResult).pure[F]
                  }
              }
            case _ => (LoginResult.InvalidCredentials: LoginResult).pure[F]
          }
        } yield result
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
