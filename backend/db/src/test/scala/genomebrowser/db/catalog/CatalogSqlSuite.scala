package genomebrowser.db.catalog

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.testkit.DatabaseSuite

class CatalogSqlSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  import CatalogSql.*

  test("assemblies")(check(assemblies))
  test("assemblyByAccession")(check(assemblyByAccession("GCF_000000001.1")))
  test("sequences")(check(sequences))
  test("sequencesOf")(check(sequencesOf(1L)))
  test("annotationSets")(check(annotationSets))
  test("annotationSetsOf")(check(annotationSetsOf(1L)))
  test("organismByTaxon")(check(organismByTaxon(1)))
  test("insertOrganism")(check(insertOrganism("x", 1)))
  test("lockAssembly")(check(lockAssembly("x")))
  test("insertAssembly")(check(insertAssembly(1L, "x", "y", "z")))
  test("insertSequence")(check(insertSequence))
  test("hasDefault")(check(hasDefault(1L)))
  test("insertAnnotationSet")(check(insertAnnotationSet(1L, "a", "b", "c", true)))

  dbTest("round trip: aliases array and one default per assembly") { xa =>
    val prog = for {
      oid <- insertOrganism("Spikeus testensis", 900000).withUniqueGeneratedKeys[Long]("id")
      aid <- insertAssembly(oid, "GCF_000000001.1", "spike", "NCBI RefSeq").withUniqueGeneratedKeys[Long]("id")
      _ <- insertSequence.updateMany(
        List(
          SequenceInsert(aid, 0, "NC_000001.1", 5000L, List("1", "chr1")),
          SequenceInsert(aid, 1, "NW_000003.1", 800L, Nil)
        )
      )
      _ <- insertAnnotationSet(aid, "ncbi-refseq-test1", "NCBI RefSeq", "TEST1", true).run
      seqs <- sequencesOf(aid).to[List]
    } yield (aid, seqs)
    prog
      .transact(xa)
      .flatMap { case (aid, seqs) =>
        insertAnnotationSet(aid, "ncbi-refseq-test2", "NCBI RefSeq", "TEST2", true).run
          .transact(xa)
          .attemptSql
          .map(second => (seqs, second))
      }
      .map { case (seqs, second) =>
        assertEquals(seqs.map(_.aliases), List(List("1", "chr1"), Nil))
        assertEquals(second.left.toOption.map(_.getSQLState), Some("23505"))
      }
  }
}
