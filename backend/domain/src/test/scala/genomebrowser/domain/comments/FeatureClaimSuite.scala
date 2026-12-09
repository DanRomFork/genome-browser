package genomebrowser.domain.comments

import genomebrowser.domain.comments.CommentError.InvalidFeatureContext
import munit.FunSuite

class FeatureClaimSuite extends FunSuite {

  private def fields(r: Either[List[CommentError], FeatureClaim]): List[String] =
    r.swap.getOrElse(fail("expected errors")).collect { case InvalidFeatureContext(field, _) => field }

  test("a valid claim keeps its parts") {
    val c = FeatureClaim.from("ncbi-refseq-test1", "rna-XM_900001.1", "exon").fold(e => fail(e.toString), identity)
    assertEquals(c.annotationSet.value, "ncbi-refseq-test1")
    assertEquals(c.featureId, "rna-XM_900001.1")
    assertEquals(c.part, FeaturePart.Exon)
  }

  test("every part is accepted") {
    FeaturePart.all.foreach(p => assert(FeatureClaim.from("s1", "g", p.value).isRight, p.value))
    assertEquals(FeaturePart.all.map(_.value), List("gene", "transcript", "exon", "intron"))
  }

  test("FeaturePart.from is exact") {
    assertEquals(FeaturePart.from("gene"), Some(FeaturePart.Gene))
    assertEquals(FeaturePart.from("Gene"), None)
    assertEquals(FeaturePart.from("cds"), None)
    assertEquals(FeaturePart.from(""), None)
    assertEquals(FeaturePart.from(" exon"), None)
  }

  test("an unknown part names the allowed ones") {
    val r = FeatureClaim.from("s1", "g", "cds")
    assertEquals(fields(r), List("part"))
    r.left.foreach(es =>
      assert(es.collect { case InvalidFeatureContext(_, m) => m }.exists(_.contains("gene, transcript, exon, intron")))
    )
  }

  test("set shapes: uppercase, reserved word, empty, too long") {
    List("Upper", "sequence", "", "a" * 65, "-a", "a b").foreach { s =>
      assertEquals(fields(FeatureClaim.from(s, "g", "gene")), List("annotation_set_id"), s)
    }
  }

  test("a 64-character set id is fine") {
    assert(FeatureClaim.from("a" * 64, "g", "gene").isRight)
  }

  test("feature id shapes: empty, space, control, non-ASCII, 256 characters") {
    List("", "a b", "a\nb", "é", "x" * 256).foreach { id =>
      assertEquals(fields(FeatureClaim.from("s1", id, "gene")), List("feature_id"), id)
    }
    assert(FeatureClaim.from("s1", "x" * 255, "gene").isRight)
    assert(FeatureClaim.from("s1", "rna-XM_1.1:a%2Cb", "gene").isRight)
  }

  test("a trailing newline in the feature id is rejected") {
    assertEquals(fields(FeatureClaim.from("s1", "abc\n", "gene")), List("feature_id"))
  }

  test("all errors are reported together, in field order") {
    assertEquals(fields(FeatureClaim.from("BAD", "", "cds")), List("annotation_set_id", "feature_id", "part"))
    assertEquals(fields(FeatureClaim.from("s1", "", "cds")), List("feature_id", "part"))
  }
}
