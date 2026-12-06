package genomebrowser.domain.accounts

final case class NewAccount private (
    invite: SecretToken,
    email: EmailAddress,
    displayName: DisplayName,
    password: NewPassword
)

object NewAccount {

  /** Validates every field and reports all failures, not just the first. */
  def from(
      inviteToken: String,
      email: String,
      displayName: String,
      password: String,
      acceptTerms: Boolean
  ): Either[List[AccountError], NewAccount] = {
    val invite = SecretToken.from(inviteToken)
    val address = EmailAddress.from(email)
    val name = DisplayName.from(displayName)
    val pw = NewPassword.from(password)
    val terms = Either.cond(acceptTerms, (), AccountError.TermsNotAccepted)
    (invite, address, name, pw, terms) match {
      case (Right(i), Right(e), Right(n), Right(p), Right(_)) => Right(new NewAccount(i, e, n, p))
      case _ => Left(List(invite, address, name, pw, terms).collect { case Left(error) => error })
    }
  }
}
