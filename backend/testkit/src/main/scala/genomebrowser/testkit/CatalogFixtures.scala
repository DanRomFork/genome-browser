package genomebrowser.testkit

import genomebrowser.domain.catalog.*

/** Mirrors `test/fixtures/tiny`. */
object CatalogFixtures {
  private def ok[A](value: Either[CatalogError, A]): A =
    value.fold(e => throw new IllegalArgumentException(e.message), x => x)

  private def sequence(name: String, length: Long, aliases: String*): RefSequence =
    RefSequence(ok(SequenceName.from(name)), length, aliases.toList.map(a => ok(SequenceName.from(a))))

  val tiny: AssemblyRegistration =
    AssemblyRegistration
      .from(
        accession = ok(Accession.from("GCF_000000001.1")),
        name = "spike",
        source = "NCBI RefSeq",
        organism = Organism("Spikeus testensis", ok(TaxonId.from(900000))),
        sequences = List(
          sequence("NC_000001.1", 5000, "1", "CM900001.1", "chr1"),
          sequence("NC_000002.1", 3000, "2", "CM900002.1", "chr2"),
          sequence("NW_000003.1", 800, "scaffold3", "JAAAAA900003.1")
        ),
        annotationSet = NewAnnotationSet(ok(AnnotationSetId.from("ncbi-refseq-test1")), "NCBI RefSeq", "TEST1")
      )
      .fold(es => throw new IllegalArgumentException(es.map(_.message).mkString("; ")), x => x)
}
