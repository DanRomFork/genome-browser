package genomebrowser.domain.comments

import munit.FunSuite

class FeatureContextSuite extends FunSuite {
  private def ok = ("ncbi-refseq-test1", "exon-XM_1-3", "exon", "exon 3")
  private def from(t: (String, String, String, String)) = FeatureContext.from(t._1, t._2, t._3, t._4)
  private def fields(r: Either[List[CommentError], ?]): List[String] =
    r.left.getOrElse(Nil).collect { case CommentError.InvalidFeatureContext(f, _) => f }

  test("a valid context is built and exposes its parts") {
    val c = from(ok).fold(e => fail(e.toString), identity)
    assertEquals(c.annotationSet.value, "ncbi-refseq-test1")
    assertEquals(c.featureId, "exon-XM_1-3")
    assertEquals(c.featureType, "exon")
    assertEquals(c.label, "exon 3")
  }

  test("the label is stripped") {
    assertEquals(from(ok.copy(_4 = "  exon 3 \t")).map(_.label), Right("exon 3"))
  }

  test("label limits: 1 and 200 code points ok, 200+1 and blank rejected, astral is one") {
    assert(from(ok.copy(_4 = "a")).isRight)
    assert(from(ok.copy(_4 = "a" * 200)).isRight)
    assertEquals(fields(from(ok.copy(_4 = "a" * 201))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = ""))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = "   "))), List("label"))
    val astral = new String(Character.toChars(0x1f9ec))
    assert(from(ok.copy(_4 = astral * 200)).isRight)
    assertEquals(fields(from(ok.copy(_4 = astral * 201))), List("label"))
  }

  test("a label is measured after stripping") {
    assert(from(ok.copy(_4 = " " + "a" * 200 + " ")).isRight)
  }

  test("label rejects control, line and paragraph separators") {
    assertEquals(fields(from(ok.copy(_4 = "a\nb"))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = "a\tb"))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = "a\u0000b"))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = "a b"))), List("label"))
    assertEquals(fields(from(ok.copy(_4 = "a b"))), List("label"))
  }

  test("feature_id limits: 1 and 255 printable ASCII ok; empty, 256, space, non-ASCII rejected") {
    assert(from(ok.copy(_2 = "x")).isRight)
    assert(from(ok.copy(_2 = "!" * 255)).isRight)
    assert(from(ok.copy(_2 = "~")).isRight)
    assertEquals(fields(from(ok.copy(_2 = ""))), List("feature_id"))
    assertEquals(fields(from(ok.copy(_2 = "x" * 256))), List("feature_id"))
    assertEquals(fields(from(ok.copy(_2 = "a b"))), List("feature_id"))
    assertEquals(fields(from(ok.copy(_2 = "é"))), List("feature_id"))
    assertEquals(fields(from(ok.copy(_2 = "a\n"))), List("feature_id"))
  }

  test("feature_type limits: 1 and 64 ok, 65 and empty rejected") {
    assert(from(ok.copy(_3 = "t" * 64)).isRight)
    assertEquals(fields(from(ok.copy(_3 = "t" * 65))), List("feature_type"))
    assertEquals(fields(from(ok.copy(_3 = ""))), List("feature_type"))
    assertEquals(fields(from(ok.copy(_3 = "a b"))), List("feature_type"))
  }

  test("annotation set id: 'sequence', uppercase, empty, too long rejected") {
    assertEquals(fields(from(ok.copy(_1 = "sequence"))), List("annotation_set_id"))
    assertEquals(fields(from(ok.copy(_1 = "Upper"))), List("annotation_set_id"))
    assertEquals(fields(from(ok.copy(_1 = ""))), List("annotation_set_id"))
    assertEquals(fields(from(ok.copy(_1 = "a" * 65))), List("annotation_set_id"))
    assert(from(ok.copy(_1 = "a" * 64)).isRight)
    assert(from(ok.copy(_1 = "sequence2")).isRight)
  }

  test("all errors are collected in field order") {
    assertEquals(
      fields(from(("SEQUENCE", "", "", ""))),
      List("annotation_set_id", "feature_id", "feature_type", "label")
    )
    assertEquals(fields(from(("sequence", ok._2, "bad type", ok._4))), List("annotation_set_id", "feature_type"))
  }

  test("error messages name the field") {
    val msgs = from(("sequence", "", "x", "y")).left.getOrElse(Nil).map(_.message)
    assert(msgs.forall(_.startsWith("feature_context.")), msgs.toString)
  }
}
