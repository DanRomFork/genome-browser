package genomebrowser.domain.comments

import genomebrowser.domain.Span
import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

class MarkerRegionSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private def span(s: Long, e: Long) = Span.from(s, e).fold(x => fail(x.message), identity)

  test("clamp examples") {
    assertEquals(MarkerRegion.clamp(-5, 100, 50), Right(Some(span(0, 50))))
    assertEquals(MarkerRegion.clamp(60, 70, 50), Right(None))
    assertEquals(MarkerRegion.clamp(10, 10, 50), Right(None))
    assertEquals(MarkerRegion.clamp(11, 10, 50), Left(CommentError.InvertedRegion))
    assertEquals(MarkerRegion.clamp(0, 5435, 5000), Right(Some(span(0, 5000))))
    assertEquals(MarkerRegion.clamp(10, 20, 50), Right(Some(span(10, 20))))
  }

  test("clamp edges: touching the end, negative region, extreme values") {
    assertEquals(MarkerRegion.clamp(50, 60, 50), Right(None))
    assertEquals(MarkerRegion.clamp(49, 60, 50), Right(Some(span(49, 50))))
    assertEquals(MarkerRegion.clamp(-10, -1, 50), Right(None))
    assertEquals(MarkerRegion.clamp(-10, 0, 50), Right(None))
    assertEquals(MarkerRegion.clamp(-10, 1, 50), Right(Some(span(0, 1))))
    assertEquals(MarkerRegion.clamp(Long.MinValue, Long.MaxValue, 50), Right(Some(span(0, 50))))
    assertEquals(MarkerRegion.clamp(Long.MaxValue, Long.MaxValue, 50), Right(None))
    assertEquals(MarkerRegion.clamp(Long.MaxValue, Long.MinValue, 50), Left(CommentError.InvertedRegion))
  }

  test("InvertedRegion message") {
    assertEquals(CommentError.InvertedRegion.message, "start must not be greater than end")
  }

  test("binWidth examples") {
    assertEquals(MarkerRegion.binWidth(span(0, 100)), 1L)
    assertEquals(MarkerRegion.binWidth(span(0, 101)), 2L)
    assertEquals(MarkerRegion.binWidth(span(5, 8)), 1L)
    assertEquals(MarkerRegion.binWidth(span(0, 1)), 1L)
    assertEquals(MarkerRegion.binWidth(span(0, 200)), 2L)
    assertEquals(MarkerRegion.binWidth(span(0, 201)), 3L)
    assertEquals(MarkerRegion.binWidth(span(0, 1000000)), 10000L)
  }

  test("bin examples: clipped last bin") {
    val r = span(10, 35)
    val w = MarkerRegion.binWidth(r) // 1
    assertEquals(w, 1L)
    val r2 = span(0, 5435)
    val w2 = MarkerRegion.binWidth(r2) // 55
    assertEquals(w2, 55L)
    assertEquals(MarkerRegion.bin(r2, w2, 0), span(0, 55))
    assertEquals(MarkerRegion.bin(r2, w2, 98), span(5390, 5435))
    assertEquals(MarkerRegion.bin(r2, 1000, 5), span(5000, 5435))
  }

  test("out-of-range index throws") {
    val r = span(0, 100) // width 1: bins 0..99
    assertEquals(MarkerRegion.bin(r, 1, 99), span(99, 100))
    val _ = intercept[IllegalArgumentException](MarkerRegion.bin(r, 1, 100))
    val _ = intercept[IllegalArgumentException](MarkerRegion.bin(r, 1, 500))
    val _ = intercept[IllegalArgumentException](MarkerRegion.bin(r, 1, -1))
  }

  private val genRegion: Gen[Span] = for {
    s <- Gen.oneOf(Gen.choose(0L, 1000L), Gen.choose(0L, 1L << 40))
    len <- Gen.oneOf(Gen.choose(1L, 250L), Gen.choose(1L, 1L << 32), Gen.choose(1L, 1L << 40))
  } yield span(s, s + len)

  property("bins tile the region exactly: <= 100 bins, no gaps, no overlaps, last one clipped") {
    forAll(genRegion) { r =>
      val w = MarkerRegion.binWidth(r)
      assert(w >= 1)
      val n = (r.length + w - 1) / w
      assert(n >= 1 && n <= CommentPolicy.MarkerBinCount, s"bins=$n")
      val bins = (0L until n).map(MarkerRegion.bin(r, w, _)).toList
      assertEquals(bins.head.start, r.start)
      assertEquals(bins.last.end, r.end)
      bins.zip(bins.drop(1)).foreach { case (a, b) => assertEquals(a.end, b.start) }
      assertEquals(bins.map(_.length).sum, r.length)
      assert(bins.dropRight(1).forall(_.length == w))
      assert(bins.last.length >= 1 && bins.last.length <= w)
      assertEquals(bins.size.toLong, n)
      // the index n is out of range
      val _ = intercept[IllegalArgumentException](MarkerRegion.bin(r, w, n))
    }
  }

  property("every position of the region lies in exactly the bin (pos - start) / width") {
    forAll(genRegion, Gen.choose(0.0, 1.0)) { (r, f) =>
      val w = MarkerRegion.binWidth(r)
      val pos = r.start + math.min(r.length - 1, (f * r.length).toLong)
      val i = (pos - r.start) / w
      assert(MarkerRegion.bin(r, w, i).contains(pos))
    }
  }

  property("binWidth is the smallest width giving at most 100 bins") {
    forAll(genRegion) { r =>
      val w = MarkerRegion.binWidth(r)
      if (w > 1) assert((r.length + (w - 1) - 1) / (w - 1) > 100)
    }
  }

  property("clamp: result is inside [0, length) and equals the intersection") {
    forAll(Gen.choose(-100L, 200L), Gen.choose(-100L, 200L), Gen.choose(1L, 100L)) { (a, b, len) =>
      MarkerRegion.clamp(a, b, len) match {
        case Left(_)        => assert(a > b)
        case Right(None)    => assert(math.max(a, 0L) >= math.min(b, len))
        case Right(Some(s)) =>
          assert(a <= b && s.start >= 0 && s.end <= len)
          assertEquals((s.start, s.end), (math.max(a, 0L), math.min(b, len)))
      }
    }
  }
}
