package genomebrowser.domain

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

import java.time.{Duration, Instant}

class SlidingWindowLimitSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private val now = Instant.parse("2026-12-06T10:00:00Z")
  private val Window = Duration.ofHours(1)
  private val limit = SlidingWindowLimit(20, Window)

  private val genInside: Gen[Instant] = Gen.choose(1L, Window.toNanos - 1).map(now.minusNanos)
  private val genExpired: Gen[Instant] = Gen.choose(0L, 100_000_000_000L).map(n => now.minus(Window).minusNanos(n))

  test("fewer than max events are allowed, exactly max block") {
    assertEquals(limit.decide(Nil, now), None)
    assertEquals(limit.decide(List.fill(19)(now), now), None)
    assertEquals(limit.decide(List.fill(20)(now), now), Some(3600L))
  }

  test("max of 1 blocks on a single event") {
    val one = SlidingWindowLimit(1, Duration.ofSeconds(10))
    assertEquals(one.decide(Nil, now), None)
    assertEquals(one.decide(List(now.minusSeconds(4)), now), Some(6L))
  }

  test("an event exactly one window old is outside; 1 ns younger is inside") {
    val fresh = List.fill(19)(now)
    assertEquals(limit.decide(now.minus(Window) :: fresh, now), None)
    assertEquals(limit.decide(now.minus(Window).plusNanos(1) :: fresh, now), Some(1L))
  }

  test("Retry-After rounds up and is at least 1") {
    def with0(oldest: Instant) = limit.decide(oldest :: List.fill(19)(now), now)
    assertEquals(with0(now.minusSeconds(1)), Some(3599L))
    assertEquals(with0(now.minusSeconds(3599).minusNanos(500_000_000)), Some(1L))
    assertEquals(with0(now.minusSeconds(3598).minusNanos(1)), Some(2L))
    assertEquals(with0(now.minus(Window).plusNanos(1)), Some(1L))
  }

  test("future events are counted (they are after the cutoff)") {
    assertEquals(limit.decide(List.fill(20)(now.plusSeconds(5)), now), Some(3605L))
  }

  property("blocked iff at least max events are inside the window") {
    forAll(Gen.listOfN(30, Gen.oneOf(genInside, genExpired))) { es =>
      val inside = es.count(_.isAfter(now.minus(Window)))
      assertEquals(limit.decide(es, now).isDefined, inside >= 20)
    }
  }

  property("Retry-After is in 1..window and the key is free at now + Retry-After") {
    forAll(Gen.choose(20, 40).flatMap(Gen.listOfN(_, genInside))) { es =>
      val r = limit.decide(es, now).getOrElse(fail("expected blocked"))
      assert(r >= 1 && r <= 3600, r.toString)
      val nanosLeft = Duration.between(now, es.min.plus(Window)).toNanos
      assertEquals(r, math.max(1L, (nanosLeft + 999_999_999L) / 1_000_000_000L))
    }
  }

  property("input order does not matter") {
    forAll(Gen.listOfN(25, Gen.oneOf(genInside, genExpired))) { es =>
      assertEquals(limit.decide(es.reverse, now), limit.decide(es.sorted, now))
    }
  }
}
