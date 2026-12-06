package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

class TimelineSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny
  import CommentStatus.{Deleted => D, Hidden => H, Visible => V}

  private def shown(xs: List[CommentStatus]) = Timeline.shown(xs)(identity)

  test("examples") {
    assertEquals(shown(Nil), Nil)
    assertEquals(shown(List(V)), List(V))
    assertEquals(shown(List(D, V)), List(D, V))
    assertEquals(shown(List(V, D)), List(V))
    assertEquals(shown(List(D, D, V, H)), List(D, D, V))
    assertEquals(shown(List(D, H, D)), Nil)
    assertEquals(shown(List(H)), Nil)
    assertEquals(shown(List(V, D, V, D, H)), List(V, D, V))
  }

  test("elements are returned untouched and keep their order") {
    val xs = List(("a", D), ("b", V), ("c", H), ("d", V), ("e", D))
    assertEquals(Timeline.shown(xs)(_._2).map(_._1), List("a", "b", "c", "d"))
  }

  property("shown is the prefix up to the last visible; every visible one is kept; no trailing non-visible") {
    forAll(Gen.listOf(Gen.oneOf[CommentStatus](V, H, D))) { xs =>
      val s = shown(xs)
      assertEquals(s.count(_ == V), xs.count(_ == V))
      assertEquals(xs.take(s.size), s)
      if (s.nonEmpty) assertEquals(s.last, V)
      assertEquals(s.isEmpty, !xs.contains(V))
      assertEquals(shown(s), s) // idempotent
    }
  }
}
