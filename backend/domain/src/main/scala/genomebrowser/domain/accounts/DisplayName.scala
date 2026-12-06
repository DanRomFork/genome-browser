package genomebrowser.domain.accounts

import java.text.Normalizer

final case class DisplayName private (value: String) extends AnyVal

object DisplayName {
  private val Reserved = "deleted user"

  def from(raw: String): Either[AccountError, DisplayName] = {
    val name = Normalizer.normalize(raw, Normalizer.Form.NFC).strip()
    val length = name.codePointCount(0, name.length)
    if (length < 1 || length > AccountPolicy.DisplayNameMax)
      Left(AccountError.InvalidDisplayName(s"must be 1 to ${AccountPolicy.DisplayNameMax} characters"))
    else if (name.codePoints().anyMatch(isForbidden))
      Left(AccountError.InvalidDisplayName("must not contain control or line separator characters"))
    else if (name.equalsIgnoreCase(Reserved))
      Left(AccountError.InvalidDisplayName("is reserved"))
    else Right(new DisplayName(name))
  }

  private def isForbidden(cp: Int): Boolean = {
    val t = Character.getType(cp)
    t == Character.CONTROL.toInt || t == Character.LINE_SEPARATOR.toInt || t == Character.PARAGRAPH_SEPARATOR.toInt
  }
}
