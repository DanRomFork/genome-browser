package genomebrowser.db.catalog

import cats.effect.MonadCancelThrow
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.catalog.*

import java.sql.SQLException
import scala.util.control.NoStackTrace

trait CatalogRegistrar[F[_]] {

  /** Idempotent: re-registering identical data returns `AlreadyRegistered`. A conflict writes nothing. */
  def register(registration: AssemblyRegistration): F[RegistrationResult]
}

object CatalogRegistrar {
  private val UniqueViolation = "23505"

  // Raised inside the transaction so that it rolls back, and turned into a result outside it.
  private final case class ConflictException(reason: RegistrationConflict) extends RuntimeException with NoStackTrace

  def database[F[_]: MonadCancelThrow](xa: Transactor[F]): CatalogRegistrar[F] =
    new CatalogRegistrar[F] {
      override def register(registration: AssemblyRegistration): F[RegistrationResult] =
        run(registration).transact(xa).recover {
          case ConflictException(reason)                           => RegistrationResult.Conflict(reason)
          case e: SQLException if e.getSQLState == UniqueViolation =>
            RegistrationResult.Conflict(RegistrationConflict.ConcurrentRegistration)
        }
    }

  private def conflict[A](reason: RegistrationConflict): ConnectionIO[A] =
    ConflictException(reason).raiseError[ConnectionIO, A]

  private def run(r: AssemblyRegistration): ConnectionIO[RegistrationResult] =
    for {
      existing <- CatalogSql.lockAssembly(r.accession.value).option
      assemblyId <- existing.fold(createAssembly(r))(checkExisting(r, _))
      outcome <- registerSet(r, assemblyId, newAssembly = existing.isEmpty)
    } yield outcome

  private def createAssembly(r: AssemblyRegistration): ConnectionIO[Long] =
    for {
      organismId <- CatalogSql.organismByTaxon(r.organism.taxonId.value).option.flatMap {
        case Some((id, name)) if name == r.organism.scientificName => id.pure[ConnectionIO]
        case Some((_, name))                                       =>
          conflict[Long](
            RegistrationConflict.OrganismMismatch(r.organism.taxonId.value, name, r.organism.scientificName)
          )
        case None =>
          CatalogSql
            .insertOrganism(r.organism.scientificName, r.organism.taxonId.value)
            .withUniqueGeneratedKeys[Long]("id")
      }
      assemblyId <- CatalogSql
        .insertAssembly(organismId, r.accession.value, r.name, r.source)
        .withUniqueGeneratedKeys[Long]("id")
      inserts = r.sequences.zipWithIndex.map { case (s, ordinal) =>
        CatalogSql.SequenceInsert(assemblyId, ordinal, s.name.value, s.length, s.aliases.map(_.value))
      }
      _ <- CatalogSql.insertSequence.updateMany(inserts)
    } yield assemblyId

  private def checkExisting(r: AssemblyRegistration, row: CatalogSql.AssemblyRow): ConnectionIO[Long] = {
    val accession = r.accession.value
    if (row.taxonId != r.organism.taxonId.value)
      conflict(RegistrationConflict.TaxonMismatch(accession, row.taxonId, r.organism.taxonId.value))
    else if (row.scientificName != r.organism.scientificName)
      conflict(RegistrationConflict.OrganismMismatch(row.taxonId, row.scientificName, r.organism.scientificName))
    else if (row.name != r.name) conflict(RegistrationConflict.AssemblyMismatch(accession, "name"))
    else if (row.source != r.source) conflict(RegistrationConflict.AssemblyMismatch(accession, "source"))
    else
      CatalogSql.sequencesOf(row.id).to[List].flatMap { stored =>
        val requested = r.sequences.map(s => (s.name.value, s.length, s.aliases.map(_.value)))
        if (stored.map(s => (s.name, s.length, s.aliases)) == requested) row.id.pure[ConnectionIO]
        else conflict(RegistrationConflict.SequencesMismatch(accession))
      }
  }

  private def registerSet(
      r: AssemblyRegistration,
      assemblyId: Long,
      newAssembly: Boolean
  ): ConnectionIO[RegistrationResult] = {
    val set = r.annotationSet
    val accession = r.accession.value
    CatalogSql.annotationSetsOf(assemblyId).to[List].flatMap { sets =>
      sets.find(_.slug == set.id.value) match {
        case Some(s) if s.source == set.source && s.release == set.release =>
          (RegistrationResult.AlreadyRegistered: RegistrationResult).pure[ConnectionIO]
        case Some(_) => conflict(RegistrationConflict.AnnotationSetMismatch(accession, set.id.value))
        case None    =>
          sets.find(s => s.source == set.source && s.release == set.release) match {
            case Some(s) =>
              conflict(RegistrationConflict.DuplicateRelease(accession, set.source, set.release, s.slug))
            case None =>
              for {
                hasDefault <- CatalogSql.hasDefault(assemblyId).unique
                isDefault = !hasDefault
                _ <- CatalogSql.insertAnnotationSet(assemblyId, set.id.value, set.source, set.release, isDefault).run
              } yield RegistrationResult.Registered(newAssembly, isDefault, r.sequences.size)
          }
      }
    }
  }
}
