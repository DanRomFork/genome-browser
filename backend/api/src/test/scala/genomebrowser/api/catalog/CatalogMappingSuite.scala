package genomebrowser.api.catalog

import genomebrowser.domain.catalog.*
import munit.FunSuite

import java.time.{Instant, OffsetDateTime, ZoneOffset}

class CatalogMappingSuite extends FunSuite {
  private def ok[A](e: Either[CatalogError, A]): A = e.fold(x => fail(x.message), identity)
  private def name(s: String): SequenceName = ok(SequenceName.from(s))

  private val first = Instant.parse("2026-12-05T10:00:00Z")
  private val second = Instant.parse("2026-12-06T23:59:59.123456Z")

  private val domainAssembly = Assembly(
    accession = ok(Accession.from("GCF_000000001.1")),
    name = "spike",
    source = "NCBI RefSeq",
    organism = Organism("Spikeus testensis", ok(TaxonId.from(900000))),
    sequences = List(
      RefSequence(name("NC_000002.1"), 3000L, List(name("2"), name("chr2"))),
      RefSequence(name("NC_000001.1"), 5000000000L, Nil)
    ),
    annotationSets = List(
      AnnotationSet(ok(AnnotationSetId.from("ncbi-refseq-test1")), "NCBI RefSeq", "TEST1", isDefault = true, first),
      AnnotationSet(ok(AnnotationSetId.from("ncbi-refseq-test2")), "NCBI RefSeq", "TEST2", isDefault = false, second)
    )
  )

  test("maps every field of an assembly") {
    val a = CatalogMapping.assembly(domainAssembly)
    assertEquals(a.accession, "GCF_000000001.1")
    assertEquals(a.name, "spike")
    assertEquals(a.source, "NCBI RefSeq")
    assertEquals(a.organism.scientificName, "Spikeus testensis")
    assertEquals(a.organism.taxonId, 900000)
    assertEquals(
      a.sequences.map(s => (s.name, s.length, s.aliases)),
      Vector(
        ("NC_000002.1", 3000L, Vector("2", "chr2")),
        ("NC_000001.1", 5000000000L, Vector.empty[String])
      )
    )
    assertEquals(
      a.annotationSets.map(s => (s.id, s.source, s.release, s.isDefault)),
      Vector(
        ("ncbi-refseq-test1", "NCBI RefSeq", "TEST1", true),
        ("ncbi-refseq-test2", "NCBI RefSeq", "TEST2", false)
      )
    )
  }

  test("converts Instant to OffsetDateTime at UTC without losing the instant") {
    val sets = CatalogMapping.assembly(domainAssembly).annotationSets
    assertEquals(sets.map(_.importedAt.getOffset), Vector(ZoneOffset.UTC, ZoneOffset.UTC))
    assertEquals(sets.map(_.importedAt.toInstant), Vector(first, second))
    assertEquals(sets.head.importedAt, OffsetDateTime.parse("2026-12-05T10:00:00Z"))
  }

  test("a list maps in order and an empty list maps to an empty vector") {
    val other = domainAssembly.copy(accession = ok(Accession.from("GCF_000000002.1")))
    assertEquals(
      CatalogMapping.assemblyList(List(domainAssembly, other)).assemblies.map(_.accession),
      Vector("GCF_000000001.1", "GCF_000000002.1")
    )
    assertEquals(CatalogMapping.assemblyList(Nil).assemblies, Vector.empty)
  }

  test("an assembly without annotation sets maps to an empty vector") {
    assertEquals(CatalogMapping.assembly(domainAssembly.copy(annotationSets = Nil)).annotationSets, Vector.empty)
  }
}
