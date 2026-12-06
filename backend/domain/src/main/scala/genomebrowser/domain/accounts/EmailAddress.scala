package genomebrowser.domain.accounts

import java.util.Locale
import scala.util.matching.Regex

/** A normalised email address: lowercase printable ASCII with exactly one `@`. */
final case class EmailAddress private (value: String) extends AnyVal

object EmailAddress {
  val MinLength: Int = 3
  val MaxLength: Int = 254

  /** Identical to the pattern in openapi.yaml and in the database function `account_valid_email`. */
  val PatternString: String = """^[!-?\[-~]+@[!-?\[-~]+$"""
  val Pattern: Regex = PatternString.r

  def key(raw: String): String = raw.strip().toLowerCase(Locale.ROOT)

  def from(raw: String): Either[AccountError, EmailAddress] = {
    val k = key(raw)
    if (k.length >= MinLength && k.length <= MaxLength && Pattern.matches(k)) Right(new EmailAddress(k))
    else Left(AccountError.InvalidEmail)
  }
}
