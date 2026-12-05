package genomebrowser.domain

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.{forAll, propBoolean}

class SpanSuite extends ScalaCheckSuite {

  private def span(s: Long, e: Long): Span =
    Span.from(s, e).fold(err => fail(s"expected valid span: ${err.message}"), identity)

  private val nonNeg: Gen[Long] = Gen.choose(0L, Long.MaxValue)

  // ---- Span.from: examples ----

  test("from accepts a normal span") {
    val s = span(10, 20)
    assertEquals((s.start, s.end, s.length), (10L, 20L, 10L))
  }

  test("from accepts a single-base span with length 1") {
    assertEquals(span(5, 6).length, 1L)
    assertEquals(span(0, 1).length, 1L)
  }

  test("from rejects negative start") {
    assertEquals(Span.from(-1, 5), Left(SpanError.NegativeStart(-1)))
  }

  test("from rejects empty span") {
    assertEquals(Span.from(5, 5), Left(SpanError.EmptyOrInverted(5, 5)))
  }

  test("from rejects inverted span") {
    assertEquals(Span.from(9, 3), Left(SpanError.EmptyOrInverted(9, 3)))
  }

  test("from reports negative start before inverted") {
    assertEquals(Span.from(-5, -10), Left(SpanError.NegativeStart(-5)))
  }

  test("from rejects zero-length at origin") {
    assertEquals(Span.from(0, 0), Left(SpanError.EmptyOrInverted(0, 0)))
  }

  test("error messages name the offending values") {
    val neg = Span.from(-7, 5).left.toOption.get.message
    assert(neg.contains("-7"), neg)
    val inv = Span.from(9, 3).left.toOption.get.message
    assert(inv.contains("9") && inv.contains("3"), inv)
    val beyond = Span.within(0, 150, 100).left.toOption.get.message
    assert(beyond.contains("150") && beyond.contains("100"), beyond)
    val badLen = Span.within(0, 1, -4).left.toOption.get.message
    assert(badLen.contains("-4"), badLen)
  }

  test("from handles Long extremes without overflow") {
    val big = span(0, Long.MaxValue)
    assertEquals(big.length, Long.MaxValue)
    val last = span(Long.MaxValue - 1, Long.MaxValue)
    assertEquals(last.length, 1L)
    assertEquals(Span.from(Long.MaxValue, Long.MaxValue), Left(SpanError.EmptyOrInverted(Long.MaxValue, Long.MaxValue)))
    assertEquals(Span.from(Long.MinValue, 5), Left(SpanError.NegativeStart(Long.MinValue)))
    assertEquals(Span.from(0, Long.MinValue), Left(SpanError.EmptyOrInverted(0, Long.MinValue)))
  }

  // ---- Span.from: properties ----

  property("from is valid iff 0 <= start < end") {
    forAll { (s: Long, e: Long) =>
      Span.from(s, e).isRight == (0 <= s && s < e)
    }
  }

  property("valid spans keep their bounds and have length end - start > 0") {
    forAll(nonNeg, nonNeg) { (a, b) =>
      (a != b) ==> {
        val (s, e) = (math.min(a, b), math.max(a, b))
        val sp = span(s, e)
        sp.start == s && sp.end == e && sp.length == e - s && sp.length > 0
      }
    }
  }

  // ---- Span.within ----

  test("within accepts the whole sequence") {
    assertEquals(Span.within(0, 100, 100).map(s => (s.start, s.end)), Right((0L, 100L)))
  }

  test("within accepts the last base, rejects end = L + 1") {
    assertEquals(Span.within(99, 100, 100).map(_.length), Right(1L))
    assertEquals(Span.within(99, 101, 100), Left(SpanError.BeyondSequenceEnd(101, 100)))
    assertEquals(Span.within(100, 101, 100), Left(SpanError.BeyondSequenceEnd(101, 100)))
  }

  test("within rejects sequence length <= 0") {
    assertEquals(Span.within(0, 1, 0), Left(SpanError.InvalidSequenceLength(0)))
    assertEquals(Span.within(0, 1, -1), Left(SpanError.InvalidSequenceLength(-1)))
  }

  test("within precedence: sequence length, then from-errors, then beyond end") {
    assertEquals(Span.within(-1, 0, 0), Left(SpanError.InvalidSequenceLength(0)))
    assertEquals(Span.within(-1, 500, 10), Left(SpanError.NegativeStart(-1)))
    assertEquals(Span.within(5, 5, 10), Left(SpanError.EmptyOrInverted(5, 5)))
    assertEquals(Span.within(20, 15, 10), Left(SpanError.EmptyOrInverted(20, 15)))
  }

  test("within at Long extremes") {
    assertEquals(
      Span.within(Long.MaxValue - 1, Long.MaxValue, Long.MaxValue).map(_.length),
      Right(1L)
    )
    assertEquals(Span.within(0, Long.MaxValue, 1), Left(SpanError.BeyondSequenceEnd(Long.MaxValue, 1)))
  }

  property("within is valid iff 0 <= s < e <= L and L > 0") {
    forAll { (s: Long, e: Long, l: Long) =>
      Span.within(s, e, l).isRight == (0 <= s && s < e && e <= l && l > 0)
    }
  }

  property("within with bounded values (dense around valid region)") {
    val g = Gen.choose(-3L, 12L)
    forAll(g, g, g) { (s, e, l) =>
      Span.within(s, e, l).isRight == (0 <= s && s < e && e <= l && l > 0)
    }
  }

  // ---- overlaps / contains ----

  test("touching spans do not overlap") {
    val a = span(0, 10)
    val b = span(10, 20)
    assert(!a.overlaps(b))
    assert(!b.overlaps(a))
  }

  test("spans sharing one base overlap") {
    assert(span(0, 11).overlaps(span(10, 20)))
    assert(span(10, 20).overlaps(span(0, 11)))
  }

  test("a span overlaps itself, including single-base") {
    assert(span(3, 9).overlaps(span(3, 9)))
    assert(span(3, 4).overlaps(span(3, 4)))
  }

  test("nested span overlaps") {
    assert(span(0, 100).overlaps(span(40, 41)))
    assert(span(40, 41).overlaps(span(0, 100)))
  }

  test("disjoint spans do not overlap") {
    assert(!span(0, 5).overlaps(span(7, 9)))
  }

  test("contains: start true, end false, last base true") {
    val s = span(10, 20)
    assert(s.contains(10))
    assert(s.contains(19))
    assert(!s.contains(20))
    assert(!s.contains(9))
  }

  test("single-base span contains only its base") {
    val s = span(5, 6)
    assert(s.contains(5))
    assert(!s.contains(6))
    assert(!s.contains(4))
  }

  property("overlaps matches the half-open formula") {
    val g = Gen.choose(0L, 20L)
    forAll(g, g, g, g) { (a, b, c, d) =>
      (a != b && c != d) ==> {
        val x = span(math.min(a, b), math.max(a, b))
        val y = span(math.min(c, d), math.max(c, d))
        x.overlaps(y) == (x.start < y.end && y.start < x.end)
      }
    }
  }

  property("overlaps is symmetric and reflexive (full Long range)") {
    forAll(nonNeg, nonNeg, nonNeg, nonNeg) { (a, b, c, d) =>
      (a != b && c != d) ==> {
        val x = span(math.min(a, b), math.max(a, b))
        val y = span(math.min(c, d), math.max(c, d))
        x.overlaps(y) == y.overlaps(x) && x.overlaps(x) &&
        x.overlaps(y) == (x.start < y.end && y.start < x.end)
      }
    }
  }

  property("touching spans [a,b) and [b,c) never overlap") {
    forAll(nonNeg, nonNeg, nonNeg) { (x, y, z) =>
      val sorted = List(x, y, z).sorted
      (sorted(0) < sorted(1) && sorted(1) < sorted(2)) ==> {
        !span(sorted(0), sorted(1)).overlaps(span(sorted(1), sorted(2))) &&
        !span(sorted(1), sorted(2)).overlaps(span(sorted(0), sorted(1)))
      }
    }
  }

  property("contains agrees with start <= p < end, and start/end boundaries") {
    forAll(nonNeg, nonNeg, Gen.choose(Long.MinValue, Long.MaxValue)) { (a, b, p) =>
      (a != b) ==> {
        val s = span(math.min(a, b), math.max(a, b))
        s.contains(p) == (s.start <= p && p < s.end) && s.contains(s.start) && !s.contains(s.end)
      }
    }
  }

  // ---- compile-time bypass ----

  test("Span cannot be constructed directly from outside") {
    val errs = compileErrors("Span(1L, 2L)")
    assert(errs.nonEmpty, "Span(1L, 2L) compiled; the apply bypasses validation")
  }

  test("new Span cannot be called from outside") {
    assert(compileErrors("new Span(1L, 2L)").nonEmpty)
  }

  test("copy cannot produce an invalid span from outside") {
    val errs = compileErrors("Span.from(1L, 2L).toOption.get.copy(start = -1L)")
    assert(errs.nonEmpty, "copy compiled; it bypasses validation")
  }
}
