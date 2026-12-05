package genomebrowser.domain.catalog

/** One assembly plus the annotation set being imported for it; the unit the registrar writes. */
final case class AssemblyRegistration private (
    accession: Accession,
    name: String,
    source: String,
    organism: Organism,
    sequences: List[RefSequence],
    annotationSet: NewAnnotationSet
)

object AssemblyRegistration {
  val MaxNameLength = 200
  val MaxSourceLength = 100
  val MaxReleaseLength = 100

  def from(
      accession: Accession,
      name: String,
      source: String,
      organism: Organism,
      sequences: List[RefSequence],
      annotationSet: NewAnnotationSet
  ): Either[List[CatalogError], AssemblyRegistration] = {
    val errors =
      List(
        text("assembly name", name, MaxNameLength),
        text("assembly source", source, MaxSourceLength),
        text("organism scientific name", organism.scientificName, MaxNameLength),
        text("annotation set source", annotationSet.source, MaxSourceLength),
        text("annotation set release", annotationSet.release, MaxReleaseLength)
      ).flatten ++
        (if (sequences.isEmpty) List(CatalogError.NoSequences) else Nil) ++
        sequences.collect { case s if s.length <= 0 => CatalogError.NonPositiveLength(s.name, s.length) } ++
        duplicates(sequences)

    if (errors.isEmpty) Right(new AssemblyRegistration(accession, name, source, organism, sequences, annotationSet))
    else Left(errors)
  }

  private def text(field: String, value: String, max: Int): Option[CatalogError] = {
    val chars = value.codePointCount(0, value.length)
    if (chars >= 1 && chars <= max) None else Some(CatalogError.InvalidText(field, max))
  }

  // Names and aliases share one namespace per assembly, so any alias can resolve to exactly one sequence.
  private def duplicates(sequences: List[RefSequence]): List[CatalogError] =
    sequences
      .flatMap(s => s.name :: s.aliases)
      .groupBy(identity)
      .collect { case (name, uses) if uses.size > 1 => name }
      .toList
      .sortBy(_.value)
      .map(CatalogError.DuplicateName(_))
}
