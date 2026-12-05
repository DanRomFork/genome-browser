package genomebrowser.db.catalog

import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant

private[db] object CatalogSql {
  final case class AssemblyRow(
      id: Long,
      accession: String,
      name: String,
      source: String,
      scientificName: String,
      taxonId: Int
  )
  final case class SequenceRow(assemblyId: Long, name: String, length: Long, aliases: List[String])
  final case class AnnotationSetRow(
      assemblyId: Long,
      slug: String,
      source: String,
      release: String,
      isDefault: Boolean,
      importedAt: Instant
  )
  final case class SequenceInsert(assemblyId: Long, ordinal: Int, name: String, length: Long, aliases: List[String])

  private val assemblyCols =
    fr"SELECT a.id, a.accession, a.name, a.source, o.scientific_name, o.taxon_id FROM assembly a JOIN organism o ON o.id = a.organism_id"

  val assemblies: Query0[AssemblyRow] = (assemblyCols ++ fr"ORDER BY o.scientific_name, a.accession").query[AssemblyRow]
  def assemblyByAccession(accession: String): Query0[AssemblyRow] =
    (assemblyCols ++ fr"WHERE a.accession = $accession").query[AssemblyRow]

  val sequences: Query0[SequenceRow] =
    sql"SELECT assembly_id, name, length, aliases FROM sequence ORDER BY assembly_id, ordinal".query[SequenceRow]
  def sequencesOf(assemblyId: Long): Query0[SequenceRow] =
    sql"SELECT assembly_id, name, length, aliases FROM sequence WHERE assembly_id = $assemblyId ORDER BY ordinal"
      .query[SequenceRow]

  private val setCols = fr"SELECT assembly_id, slug, source, release, is_default, imported_at FROM annotation_set"
  val annotationSets: Query0[AnnotationSetRow] =
    (setCols ++ fr"ORDER BY assembly_id, imported_at, slug").query[AnnotationSetRow]
  def annotationSetsOf(assemblyId: Long): Query0[AnnotationSetRow] =
    (setCols ++ fr"WHERE assembly_id = $assemblyId ORDER BY imported_at, slug").query[AnnotationSetRow]

  // writes
  def organismByTaxon(taxonId: Int): Query0[(Long, String)] =
    sql"SELECT id, scientific_name FROM organism WHERE taxon_id = $taxonId".query[(Long, String)]
  def insertOrganism(name: String, taxonId: Int): Update0 =
    sql"INSERT INTO organism (scientific_name, taxon_id) VALUES ($name, $taxonId)".update
  def lockAssembly(accession: String): Query0[AssemblyRow] =
    (assemblyCols ++ fr"WHERE a.accession = $accession FOR UPDATE OF a").query[AssemblyRow]
  def insertAssembly(organismId: Long, accession: String, name: String, source: String): Update0 =
    sql"INSERT INTO assembly (organism_id, accession, name, source) VALUES ($organismId, $accession, $name, $source)".update
  val insertSequence: Update[SequenceInsert] =
    Update[SequenceInsert]("INSERT INTO sequence (assembly_id, ordinal, name, length, aliases) VALUES (?, ?, ?, ?, ?)")
  def hasDefault(assemblyId: Long): Query0[Boolean] =
    sql"SELECT EXISTS (SELECT 1 FROM annotation_set WHERE assembly_id = $assemblyId AND is_default)".query[Boolean]
  def insertAnnotationSet(
      assemblyId: Long,
      slug: String,
      source: String,
      release: String,
      isDefault: Boolean
  ): Update0 =
    sql"INSERT INTO annotation_set (assembly_id, slug, source, release, is_default) VALUES ($assemblyId, $slug, $source, $release, $isDefault)".update
}
