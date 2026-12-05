package genomebrowser.domain.catalog

sealed trait CatalogError {
  def message: String
}

object CatalogError {
  final case class InvalidAccession(value: String) extends CatalogError {
    def message: String =
      s"invalid assembly accession '$value', expected GCA_/GCF_ followed by 9 digits, '.' and a version"
  }

  final case class InvalidAnnotationSetId(value: String) extends CatalogError {
    def message: String =
      s"invalid annotation set id '$value', expected ${AnnotationSetId.Pattern} and not '${AnnotationSetId.Reserved}'"
  }

  final case class InvalidSequenceName(value: String) extends CatalogError {
    def message: String = s"invalid sequence name '$value', expected 1 to 255 printable ASCII characters without spaces"
  }

  final case class InvalidTaxonId(value: Int) extends CatalogError {
    def message: String = s"taxon id must be > 0, got $value"
  }

  final case class InvalidText(field: String, max: Int) extends CatalogError {
    def message: String = s"$field must be 1 to $max characters"
  }

  case object NoSequences extends CatalogError {
    def message: String = "an assembly needs at least one sequence"
  }

  final case class NonPositiveLength(name: SequenceName, length: Long) extends CatalogError {
    def message: String = s"sequence ${name.value} must have a length > 0, got $length"
  }

  final case class DuplicateName(name: SequenceName) extends CatalogError {
    def message: String = s"sequence name or alias '${name.value}' is used more than once in the assembly"
  }
}
