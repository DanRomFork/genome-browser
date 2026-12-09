package genomebrowser.domain

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class DisplayCoordinatesSuite extends ScalaCheckSuite {

  private def span(s: Long, e: Long): Span =
    Span.from(s, e).fold(err => fail(s"expected valid span: ${err.message}"), identity)

  test("oneBased shifts start by one and keeps end") {
    assertEquals(DisplayCoordinates.oneBased(span(0, 1)), (1L, 1L))
    assertEquals(DisplayCoordinates.oneBased(span(1000, 2000)), (1001L, 2000L))
  }

  test("format of a single base is just the number") {
    assertEquals(DisplayCoordinates.format(span(0, 1)), "1")
    assertEquals(DisplayCoordinates.format(span(41, 42)), "42")
  }

  test("format of a range uses an en dash") {
    val out = DisplayCoordinates.format(span(1000, 2000))
    assertEquals(out, "1001–2000")
    assert(out.contains('–'))
    assert(!out.contains('-'))
  }

  test("format of the smallest multi-base span") {
    assertEquals(DisplayCoordinates.format(span(0, 2)), "1–2")
  }

  test("oneBased at Long.MaxValue does not overflow") {
    assertEquals(
      DisplayCoordinates.oneBased(span(Long.MaxValue - 1, Long.MaxValue)),
      (Long.MaxValue, Long.MaxValue)
    )
    assertEquals(DisplayCoordinates.oneBased(span(0, Long.MaxValue)), (1L, Long.MaxValue))
  }

  private val spans: Gen[Span] = for {
    s <- Gen.choose(0L, Long.MaxValue - 1)
    e <- Gen.choose(s + 1, Long.MaxValue)
  } yield span(s, e)

  property("round trip: (first - 1, last) rebuilds the span") {
    forAll(spans) { sp =>
      val (first, last) = DisplayCoordinates.oneBased(sp)
      Span.from(first - 1, last) == Right(sp)
    }
  }

  property("oneBased is (start + 1, end) with first <= last") {
    forAll(spans) { sp =>
      val (first, last) = DisplayCoordinates.oneBased(sp)
      first == sp.start + 1 && last == sp.end && first <= last
    }
  }

  property("format is a single number iff length is 1, else first-dash-last") {
    forAll(spans) { sp =>
      val (first, last) = DisplayCoordinates.oneBased(sp)
      val out = DisplayCoordinates.format(sp)
      if (sp.length == 1) out == first.toString
      else out == s"$first–$last"
    }
  }

  test("fromOneBased converts first and last base to a half-open span") {
    assertEquals(DisplayCoordinates.fromOneBased(201, 400), Right(span(200, 400)))
    assertEquals(DisplayCoordinates.fromOneBased(1, 1), Right(span(0, 1)))
  }

  test("fromOneBased rejects 0, negative and inverted input") {
    assert(DisplayCoordinates.fromOneBased(0, 5).isLeft)
    assert(DisplayCoordinates.fromOneBased(-2, 5).isLeft)
    assert(DisplayCoordinates.fromOneBased(6, 5).isLeft)
    assert(DisplayCoordinates.fromOneBased(5, 5).isRight)
  }

  test("fromOneBased at Long.MaxValue") {
    assertEquals(
      DisplayCoordinates.fromOneBased(Long.MaxValue, Long.MaxValue),
      Right(span(Long.MaxValue - 1, Long.MaxValue))
    )
  }

  property("fromOneBased inverts oneBased") {
    forAll(spans) { sp =>
      val (first, last) = DisplayCoordinates.oneBased(sp)
      DisplayCoordinates.fromOneBased(first, last) == Right(sp)
    }
  }

  property("format shows exactly the numbers fromOneBased takes") {
    forAll(spans) { sp =>
      val (first, last) = DisplayCoordinates.oneBased(sp)
      val shown = DisplayCoordinates.format(sp).split('–').map(_.toLong).toList
      val back = shown match {
        case List(only) => DisplayCoordinates.fromOneBased(only, only)
        case List(f, l) => DisplayCoordinates.fromOneBased(f, l)
        case _          => Left(SpanError.EmptyOrInverted(0, 0))
      }
      back == Right(sp) && shown.head == first && shown.last == last
    }
  }
}
