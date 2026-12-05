package genomebrowser.domain.catalog

import munit.FunSuite

class CatalogTypesSuite extends FunSuite {

  test("Accession accepts GCF and GCA accessions") {
    assertEquals(Accession.from("GCF_000001405.40").map(_.value), Right("GCF_000001405.40"))
    assertEquals(Accession.from("GCA_000000001.1").map(_.value), Right("GCA_000000001.1"))
  }

  test("Accession rejects malformed values") {
    List(
      "",
      "GCX_000000001.1",
      "gcf_000000001.1",
      "GCF_00000001.1",
      "GCF_0000000001.1",
      "GCF_000000001",
      "GCF_000000001.",
      "GCF_000000001.1 ",
      " GCF_000000001.1",
      "GCF_000000001.1\n",
      "GCF_000000001.x",
      "RS_GCF_000000001.1"
    ).foreach(s => assertEquals(Accession.from(s), Left(CatalogError.InvalidAccession(s)), s))
  }

  test("AnnotationSetId accepts slugs") {
    List("a", "0", "ncbi-refseq-rs_2024_01", "a.b_c-d", "x" * 64, "sequences", "sequence1").foreach { s =>
      assertEquals(AnnotationSetId.from(s).map(_.value), Right(s), s)
    }
  }

  test("AnnotationSetId rejects bad slugs and the reserved word") {
    List("", "Upper", "-lead", ".lead", "_lead", "has space", "x" * 65, "a/b", "a\n", "sequence", "é").foreach { s =>
      assertEquals(AnnotationSetId.from(s), Left(CatalogError.InvalidAnnotationSetId(s)), s)
    }
  }

  test("SequenceName accepts printable ASCII of 1 to 255 characters") {
    List("a", "NC_000001.1", "!~", "x" * 255, "chr1|alt").foreach { s =>
      assertEquals(SequenceName.from(s).map(_.value), Right(s), s)
    }
  }

  test("SequenceName rejects empty, long, whitespace, control and non-ASCII") {
    List("", "x" * 256, "a b", " ", "a\tb", "a\n", "\u007f", "é", "chré", "\u0000").foreach { s =>
      assertEquals(SequenceName.from(s), Left(CatalogError.InvalidSequenceName(s)), s)
    }
  }

  test("TaxonId accepts positive values") {
    assertEquals(TaxonId.from(1).map(_.value), Right(1))
    assertEquals(TaxonId.from(Int.MaxValue).map(_.value), Right(Int.MaxValue))
  }

  test("TaxonId rejects zero and negatives") {
    assertEquals(TaxonId.from(0), Left(CatalogError.InvalidTaxonId(0)))
    assertEquals(TaxonId.from(-5), Left(CatalogError.InvalidTaxonId(-5)))
    assertEquals(TaxonId.from(Int.MinValue), Left(CatalogError.InvalidTaxonId(Int.MinValue)))
  }

  test("every error has a non-empty message") {
    val errors = List(
      CatalogError.InvalidAccession("x"),
      CatalogError.InvalidAnnotationSetId("x"),
      CatalogError.InvalidSequenceName("x"),
      CatalogError.InvalidTaxonId(0),
      CatalogError.InvalidText("f", 3),
      CatalogError.NoSequences
    )
    errors.foreach(e => assert(e.message.nonEmpty, e.toString))
  }
}
