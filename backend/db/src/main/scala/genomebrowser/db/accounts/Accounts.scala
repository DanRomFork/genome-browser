package genomebrowser.db.accounts

import genomebrowser.domain.accounts.{AccountError, DisplayName, EmailAddress, User, UserId}

import java.time.Instant

private[accounts] object Accounts {

  /** Stored rows that fail domain parsing are corrupt, like in CatalogRepository. */
  def user(id: Long, email: Option[String], displayName: Option[String], createdAt: Instant): User =
    (
      email.toRight(AccountError.InvalidEmail).flatMap(EmailAddress.from),
      displayName.toRight(AccountError.InvalidEmail).flatMap(DisplayName.from)
    ) match {
      case (Right(e), Right(n)) => User(UserId(id), e, n, createdAt)
      case _ => throw new IllegalStateException(s"Stored user $id has an invalid email or display name")
    }
}
