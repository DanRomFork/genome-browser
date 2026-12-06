package genomebrowser.db.accounts

import genomebrowser.domain.accounts.{SecretToken, User}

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

final case class IssuedToken(token: SecretToken, expiresAt: Instant)

sealed trait InviteResult
object InviteResult {
  final case class Issued(invite: IssuedToken) extends InviteResult
  case object EmailInUse extends InviteResult
}
