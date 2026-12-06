package genomebrowser.domain.accounts

import java.text.Normalizer

/** A submitted password, NFKC-normalised. Never printed. */
final class Password private[accounts] (val value: String) {
  override def toString: String = "Password(<redacted>)"
}

object Password {
  private[accounts] def normalise(raw: String): String = Normalizer.normalize(raw, Normalizer.Form.NFKC)

  /** None when the input is too long to be worth hashing; callers treat that as invalid credentials. */
  def attempt(raw: String): Option[Password] =
    if (raw.length > AccountPolicy.PasswordAttemptMax) None
    else {
      val normalised = normalise(raw)
      if (normalised.length > AccountPolicy.PasswordAttemptMax) None else Some(new Password(normalised))
    }
}

/** A password that satisfies the policy for setting one. Never printed. */
final class NewPassword private (val password: Password) {
  override def toString: String = "NewPassword(<redacted>)"
}

object NewPassword {
  def from(raw: String): Either[AccountError, NewPassword] = {
    val normalised = Password.normalise(raw)
    val length = normalised.codePointCount(0, normalised.length)
    if (length < AccountPolicy.NewPasswordMin) Left(AccountError.PasswordTooShort)
    else if (length > AccountPolicy.NewPasswordMax) Left(AccountError.PasswordTooLong)
    else Right(new NewPassword(new Password(normalised)))
  }
}
