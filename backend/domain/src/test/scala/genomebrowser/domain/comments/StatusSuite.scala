package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class StatusSuite extends ScalaCheckSuite {

  test("ThreadStatus.of truth table") {
    assertEquals(ThreadStatus.of(0, 0), ThreadStatus.Deleted)
    assertEquals(ThreadStatus.of(0, 1), ThreadStatus.Hidden)
    assertEquals(ThreadStatus.of(0, 7), ThreadStatus.Hidden)
    assertEquals(ThreadStatus.of(1, 0), ThreadStatus.Visible)
    assertEquals(ThreadStatus.of(1, 5), ThreadStatus.Visible)
    assertEquals(ThreadStatus.of(9, 0), ThreadStatus.Visible)
  }

  property("ThreadStatus.of: Visible iff visible > 0, else Hidden iff hidden > 0") {
    forAll(Gen.choose(0, 50), Gen.choose(0, 50)) { (v, h) =>
      val s = ThreadStatus.of(v, h)
      assertEquals(s == ThreadStatus.Visible, v > 0)
      assertEquals(s == ThreadStatus.Hidden, v == 0 && h > 0)
      assertEquals(s == ThreadStatus.Deleted, v == 0 && h == 0)
    }
  }

  test("ThreadStatus db values round-trip") {
    assertEquals(ThreadStatus.all.map(_.dbValue), List("visible", "hidden", "deleted"))
    ThreadStatus.all.foreach(s => assertEquals(ThreadStatus.fromDb(s.dbValue), Some(s)))
    assertEquals(ThreadStatus.fromDb("Visible"), None)
    assertEquals(ThreadStatus.fromDb(""), None)
    assertEquals(ThreadStatus.fromDb("removed"), None)
  }

  test("CommentStatus db values round-trip") {
    assertEquals(CommentStatus.all.map(_.dbValue), List("visible", "hidden", "deleted"))
    CommentStatus.all.foreach(s => assertEquals(CommentStatus.fromDb(s.dbValue), Some(s)))
    assertEquals(CommentStatus.fromDb("VISIBLE"), None)
    assertEquals(CommentStatus.fromDb("x"), None)
  }
}
