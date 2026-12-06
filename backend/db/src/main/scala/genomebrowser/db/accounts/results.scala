package genomebrowser.db.accounts

import genomebrowser.domain.accounts.{DisplayName, EmailAddress, SecretToken, User, UserId}

import java.time.Instant

sealed trait SignUpResult
object SignUpResult {
  final case class SignedUp(user: User, session: SecretToken) extends SignUpResult
  case object InvalidInvite extends SignUpResult
  case object EmailMismatch extends SignUpResult
  case object EmailTaken extends SignUpResult
}

sealed trait LoginResult
object LoginResult {
  final case class LoggedIn(user: User, session: SecretToken) extends LoginResult
  case object InvalidCredentials extends LoginResult
  final case class RateLimited(retryAfterSeconds: Long) extends LoginResult
}

sealed trait ChangePasswordResult
object ChangePasswordResult {
  case object Changed extends ChangePasswordResult
  case object WrongPassword extends ChangePasswordResult
  case object NotSignedIn extends ChangePasswordResult
  final case class RateLimited(retryAfterSeconds: Long) extends ChangePasswordResult
}

sealed trait DeleteAccountResult
object DeleteAccountResult {
  case object Deleted extends DeleteAccountResult
  case object WrongPassword extends DeleteAccountResult
  case object NotSignedIn extends DeleteAccountResult
  final case class RateLimited(retryAfterSeconds: Long) extends DeleteAccountResult
}

sealed trait ResetPasswordResult
object ResetPasswordResult {
  case object Reset extends ResetPasswordResult
  case object InvalidToken extends ResetPasswordResult
}

final case class IssuedToken(token: SecretToken, expiresAt: Instant)

sealed trait InviteResult
object InviteResult {
  final case class Issued(invite: IssuedToken) extends InviteResult
  case object EmailInUse extends InviteResult
}

sealed trait ResetLinkResult
object ResetLinkResult {
  final case class Issued(reset: IssuedToken) extends ResetLinkResult
  case object NoSuchUser extends ResetLinkResult
}

final case class UserSummary(
    id: UserId,
    status: String,
    email: Option[EmailAddress],
    displayName: Option[DisplayName],
    createdAt: Instant,
    lastSeenAt: Option[Instant]
)
