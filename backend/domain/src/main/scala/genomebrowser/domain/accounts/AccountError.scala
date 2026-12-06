package genomebrowser.domain.accounts

sealed trait AccountError {
  def message: String
}

object AccountError {
  case object InvalidEmail extends AccountError {
    def message: String = "email must be 3 to 254 printable ASCII characters with exactly one '@'"
  }

  final case class InvalidDisplayName(reason: String) extends AccountError {
    def message: String = s"display name $reason"
  }

  case object PasswordTooShort extends AccountError {
    def message: String = s"password must have at least ${AccountPolicy.NewPasswordMin} characters"
  }

  case object PasswordTooLong extends AccountError {
    def message: String = s"password must have at most ${AccountPolicy.NewPasswordMax} characters"
  }

  case object TermsNotAccepted extends AccountError {
    def message: String = "the terms must be accepted"
  }

  case object InvalidToken extends AccountError {
    def message: String = "invalid token"
  }
}
