package genomebrowser.db.catalog

import cats.effect.MonadCancelThrow
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.catalog.*

trait CatalogRepository[F[_]] {
  def listAssemblies: F[List[Assembly]]
  def findAssembly(accession: Accession): F[Option[Assembly]]
}

object CatalogRepository {
  def database[F[_]: MonadCancelThrow](xa: Transactor[F]): CatalogRepository[F] =
    new CatalogRepository[F] {
      override def listAssemblies: F[List[Assembly]] =
        (for {
          rows <- CatalogSql.assemblies.to[List]
          sequences <- CatalogSql.sequences.to[List]
          sets <- CatalogSql.annotationSets.to[List]
        } yield {
          val sequencesBy = sequences.groupBy(_.assemblyId)
          val setsBy = sets.groupBy(_.assemblyId)
          rows.map(r => assemble(r, sequencesBy.getOrElse(r.id, Nil), setsBy.getOrElse(r.id, Nil)))
        }).transact(xa)

      override def findAssembly(accession: Accession): F[Option[Assembly]] =
        (for {
          row <- CatalogSql.assemblyByAccession(accession.value).option
          assembly <- row.traverse { r =>
            (CatalogSql.sequencesOf(r.id).to[List], CatalogSql.annotationSetsOf(r.id).to[List])
              .mapN(assemble(r, _, _))
          }
        } yield assembly).transact(xa)
    }

  // Stored values were validated on the way in, so a failure here means the database was edited by hand.
  private def stored[A](value: Either[CatalogError, A]): A =
    value.fold(e => throw new IllegalStateException(s"corrupt catalog row: ${e.message}"), x => x)

  private def assemble(
      row: CatalogSql.AssemblyRow,
      sequences: List[CatalogSql.SequenceRow],
      sets: List[CatalogSql.AnnotationSetRow]
  ): Assembly =
    Assembly(
      accession = stored(Accession.from(row.accession)),
      name = row.name,
      source = row.source,
      organism = Organism(row.scientificName, stored(TaxonId.from(row.taxonId))),
      sequences = sequences.map(s =>
        RefSequence(stored(SequenceName.from(s.name)), s.length, s.aliases.map(a => stored(SequenceName.from(a))))
      ),
      annotationSets = sets.map(s =>
        AnnotationSet(stored(AnnotationSetId.from(s.slug)), s.source, s.release, s.isDefault, s.importedAt)
      )
    )
}
