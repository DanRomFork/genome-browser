package genomebrowser.domain.catalog

final case class SequenceName private (value: String) extends AnyVal

object SequenceName {
  private val Pattern = "^[!-~]{1,255}$".r

  def from(s: String): Either[CatalogError, SequenceName] =
    if (Pattern.matches(s)) Right(new SequenceName(s)) else Left(CatalogError.InvalidSequenceName(s))
}
