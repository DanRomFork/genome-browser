package genomebrowser.api.catalog

import genomebrowser.api.generated.definitions as gen
import genomebrowser.domain.catalog as domain

import java.time.{OffsetDateTime, ZoneOffset}

object CatalogMapping {
  def assemblyList(assemblies: List[domain.Assembly]): gen.AssemblyList =
    gen.AssemblyList(assemblies.map(assembly).toVector)

  def assembly(a: domain.Assembly): gen.Assembly =
    gen.Assembly(
      accession = a.accession.value,
      name = a.name,
      source = a.source,
      organism = gen.Organism(a.organism.scientificName, a.organism.taxonId.value),
      sequences = a.sequences.map(sequence).toVector,
      annotationSets = a.annotationSets.map(annotationSet).toVector
    )

  private def sequence(s: domain.RefSequence): gen.Sequence =
    gen.Sequence(s.name.value, s.length, s.aliases.map(_.value).toVector)

  private def annotationSet(s: domain.AnnotationSet): gen.AnnotationSet =
    gen.AnnotationSet(
      id = s.id.value,
      source = s.source,
      release = s.release,
      isDefault = s.isDefault,
      importedAt = OffsetDateTime.ofInstant(s.importedAt, ZoneOffset.UTC)
    )
}
