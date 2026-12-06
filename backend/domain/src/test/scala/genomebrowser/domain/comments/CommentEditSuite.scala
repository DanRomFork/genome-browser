package genomebrowser.domain.comments

import munit.FunSuite

class CommentEditSuite extends FunSuite {
  test("Revision.from rejects 0 and negatives, accepts 1 and Int.MaxValue") {
    assertEquals(Revision.from(0), Left(CommentError.InvalidRevision))
    assertEquals(Revision.from(-1), Left(CommentError.InvalidRevision))
    assertEquals(Revision.from(Int.MinValue), Left(CommentError.InvalidRevision))
    assertEquals(Revision.from(1).map(_.value), Right(1))
    assertEquals(Revision.from(Int.MaxValue).map(_.value), Right(Int.MaxValue))
  }

  test("First is 1 and next adds one") {
    assertEquals(Revision.First.value, 1)
    assertEquals(Revision.First.next.value, 2)
    assertEquals(Revision.from(1), Right(Revision.First))
  }

  test("InvalidRevision has a fixed message") {
    assertEquals(CommentError.InvalidRevision.message, "expected_revision must be at least 1")
  }

  test("CommentEdit.from accepts a valid body and revision") {
    val e = CommentEdit.from("fixed", 3).fold(es => fail(es.toString), identity)
    assertEquals(e.body.value, "fixed")
    assertEquals(e.expected.value, 3)
  }

  test("CommentEdit.from reports a blank body, a long body and a bad revision, each alone") {
    assertEquals(CommentEdit.from("  ", 1), Left(List(CommentError.BlankBody)))
    assertEquals(CommentEdit.from("a" * 10001, 1), Left(List(CommentError.BodyTooLong)))
    assertEquals(CommentEdit.from("ok", 0), Left(List(CommentError.InvalidRevision)))
  }

  test("CommentEdit.from collects the body and revision errors together, body first") {
    assertEquals(CommentEdit.from("", 0), Left(List(CommentError.BlankBody, CommentError.InvalidRevision)))
    assertEquals(CommentEdit.from("a" * 10001, -5), Left(List(CommentError.BodyTooLong, CommentError.InvalidRevision)))
  }

  test("CommentEdit.from keeps the body exactly as typed") {
    val e = CommentEdit.from("  padded \n", 1).fold(es => fail(es.toString), identity)
    assertEquals(e.body.value, "  padded \n")
  }
}
