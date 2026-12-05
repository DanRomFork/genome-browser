package genomebrowser.db.catalog

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.catalog.*
import genomebrowser.testkit.CatalogFixtures

private[catalog] object CatalogTestSupport {
  final case class Counts(organisms: Int, assemblies: Int, sequences: Int, sets: Int)

  def counts(xa: Transactor[IO]): IO[Counts] =
    sql"""SELECT (SELECT count(*) FROM organism), (SELECT count(*) FROM assembly),
                 (SELECT count(*) FROM sequence), (SELECT count(*) FROM annotation_set)"""
      .query[(Int, Int, Int, Int)]
      .unique
      .map((Counts.apply _).tupled)
      .transact(xa)

  private def ok[A](e: Either[CatalogError, A]): A =
    e.fold(err => throw new IllegalArgumentException(err.message), identity)

  val tiny: AssemblyRegistration = CatalogFixtures.tiny

  /** The tiny fixture with selected fields replaced. */
  def variant(
      accession: String = tiny.accession.value,
      name: String = tiny.name,
      source: String = tiny.source,
      organismName: String = tiny.organism.scientificName,
      taxonId: Int = tiny.organism.taxonId.value,
      sequences: List[RefSequence] = tiny.sequences,
      setId: String = tiny.annotationSet.id.value,
      setSource: String = tiny.annotationSet.source,
      release: String = tiny.annotationSet.release
  ): AssemblyRegistration =
    AssemblyRegistration
      .from(
        ok(Accession.from(accession)),
        name,
        source,
        Organism(organismName, ok(TaxonId.from(taxonId))),
        sequences,
        NewAnnotationSet(ok(AnnotationSetId.from(setId)), setSource, release)
      )
      .fold(es => throw new IllegalArgumentException(es.toString), identity)
}
