package genomebrowser.domain.catalog

/** An NCBI assembly accession such as `GCF_000001405.40`. */
final case class Accession private (value: String) extends AnyVal

object Accession {
  private val Pattern = """^GC[AF]_[0-9]{9}\.[0-9]+$""".r

  def from(s: String): Either[CatalogError, Accession] =
    if (Pattern.matches(s)) Right(new Accession(s)) else Left(CatalogError.InvalidAccession(s))
}
