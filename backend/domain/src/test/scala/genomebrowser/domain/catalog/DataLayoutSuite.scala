package genomebrowser.domain.catalog

import munit.FunSuite

class DataLayoutSuite extends FunSuite {
  private def ok[A](e: Either[CatalogError, A]): A = e.fold(x => fail(x.message), identity)

  private val acc = ok(Accession.from("GCF_000000001.1"))
  private val set = ok(AnnotationSetId.from("ncbi-refseq-test1"))

  test("url prefix") {
    assertEquals(DataLayout.UrlPrefix, "/data")
  }

  test("track id is annotations- plus the set id") {
    assertEquals(DataLayout.trackId(set), "annotations-ncbi-refseq-test1")
  }

  test("sequence and annotation directories are relative paths under the accession") {
    assertEquals(DataLayout.sequenceDir(acc), "GCF_000000001.1/sequence")
    assertEquals(DataLayout.annotationDir(acc, set), "GCF_000000001.1/ncbi-refseq-test1")
  }

  test("the sequence dir equals the reserved set id and that id is rejected") {
    assertEquals(DataLayout.SequenceDir, AnnotationSetId.Reserved)
    assertEquals(DataLayout.SequenceDir, "sequence")
    assert(AnnotationSetId.from("sequence").isLeft)
    assert(AnnotationSetId.from(DataLayout.SequenceDir).isLeft)
  }

  test("sequence file names") {
    import DataLayout.SequenceFiles as F
    assertEquals(F.Fasta, "genomic.fna.gz")
    assertEquals(F.Fai, "genomic.fna.gz.fai")
    assertEquals(F.Gzi, "genomic.fna.gz.gzi")
    assertEquals(F.Aliases, "aliases.txt")
    assertEquals(F.AssemblyInfo, "assembly.tsv")
    assertEquals(F.AssemblyReport, "assembly_report.txt")
    assertEquals(
      F.All,
      List(
        "genomic.fna.gz",
        "genomic.fna.gz.fai",
        "genomic.fna.gz.gzi",
        "aliases.txt",
        "assembly.tsv",
        "assembly_report.txt"
      )
    )
    assertEquals(F.All.distinct, F.All)
  }

  test("annotation file names") {
    import DataLayout.AnnotationFiles as F
    assertEquals(F.Gff, "genes.gff.gz")
    assertEquals(F.Tbi, "genes.gff.gz.tbi")
    assertEquals(F.TrixIx, "trix/genes.gff.gz.ix")
    assertEquals(F.TrixIxx, "trix/genes.gff.gz.ixx")
    assertEquals(F.Manifest, "manifest.tsv")
    assertEquals(
      F.All,
      List("genes.gff.gz", "genes.gff.gz.tbi", "trix/genes.gff.gz.ix", "trix/genes.gff.gz.ixx", "manifest.tsv")
    )
    assertEquals(F.All.distinct, F.All)
  }
}
