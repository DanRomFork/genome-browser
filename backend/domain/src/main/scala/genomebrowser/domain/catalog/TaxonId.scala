package genomebrowser.domain.catalog

final case class TaxonId private (value: Int) extends AnyVal

object TaxonId {
  def from(i: Int): Either[CatalogError, TaxonId] =
    if (i > 0) Right(new TaxonId(i)) else Left(CatalogError.InvalidTaxonId(i))
}
