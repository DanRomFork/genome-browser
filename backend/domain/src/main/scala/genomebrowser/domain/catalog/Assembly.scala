package genomebrowser.domain.catalog

final case class Assembly(
    accession: Accession,
    name: String,
    source: String,
    organism: Organism,
    sequences: List[RefSequence],
    annotationSets: List[AnnotationSet]
) {
  def defaultSet: Option[AnnotationSet] = annotationSets.find(_.isDefault)
}
