package genomebrowser.domain.comments

import genomebrowser.domain.catalog.CatalogError
import munit.FunSuite

import java.util.UUID

class NewThreadSuite extends FunSuite {
  private val id = UUID.fromString("5f0c0000-0000-4000-8000-000000000001")
  private val ctx = Some(("ncbi-refseq-test1", "exon-1", "exon"))

  test("a valid request is built; ids wrapped") {
    val t = NewThread
      .from(id, "GCF_000000001.1", "chr1", 10L, 20L, "hello", ctx)
      .fold(e => fail(e.toString), identity)
    assertEquals(t.id, ThreadId(id))
    assertEquals(t.assembly.value, "GCF_000000001.1")
    assertEquals(t.sequence.value, "chr1")
    assertEquals((t.start, t.end), (10L, 20L))
    assertEquals(t.body.value, "hello")
    assertEquals(t.feature.map(_.featureId), Some("exon-1"))
    assertEquals(t.feature.map(_.part), Some(FeaturePart.Exon))
    assertEquals(t.feature.map(_.annotationSet.value), Some("ncbi-refseq-test1"))
  }

  test("no feature context is allowed; coordinates are not validated here") {
    val t = NewThread.from(id, "GCF_000000001.1", "chr1", 50L, -3L, "x", None)
    assert(t.isRight)
    assertEquals(t.map(_.feature), Right(None))
  }

  test("every error is collected in the order accession, sequence, body, feature context") {
    val r = NewThread.from(id, "nope", "has space", 0L, 1L, "", Some(("sequence", "", "t")))
    val errs = r.left.getOrElse(Nil)
    assertEquals(errs.size, 6, errs.toString)
    assert(errs(0).isInstanceOf[CommentError.InvalidAccession])
    assert(errs(1).isInstanceOf[CommentError.InvalidSequenceName])
    assertEquals(errs(2), CommentError.BlankBody)
    assertEquals(
      errs.drop(3).collect { case CommentError.InvalidFeatureContext(f, _) => f },
      List("annotation_set_id", "feature_id", "part")
    )
  }

  test("single failures are reported alone") {
    assertEquals(
      NewThread.from(id, "GCF_000000001.1", "chr1", 0L, 1L, "a" * 10001, None).left.map(_.toList),
      Left(List(CommentError.BodyTooLong))
    )
    val r = NewThread.from(id, "bad", "chr1", 0L, 1L, "ok", None)
    assertEquals(r.left.map(_.size), Left(1))
    r.left.foreach(es =>
      es.head match {
        case CommentError.InvalidAccession(_: CatalogError) => ()
        case other                                          => fail(other.toString)
      }
    )
  }

  test("a bad feature context alone does not hide a good body") {
    val r = NewThread.from(id, "GCF_000000001.1", "chr1", 0L, 1L, "ok", Some(("x", "y", "z")))
    assertEquals(r.left.map(_.size), Left(1))
  }
}
