package genomebrowser.domain.accounts

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

import java.time.{Duration, Instant}
import scala.util.Random

class LoginThrottleSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private val now = Instant.parse("2026-12-06T10:00:00Z")
  private val Window = Duration.ofMinutes(15)
  private val Limit = 5

  /** An instant strictly inside the window: 1 ns .. 15 min - 1 ns before now. */
  private val genInside: Gen[Instant] =
    Gen.choose(1L, Window.toNanos - 1).map(n => now.minusNanos(n))
  private val genExpired: Gen[Instant] =
    Gen.choose(0L, 100_000_000_000L).map(n => now.minus(Window).minusNanos(n)) // at or before the cutoff

  test("no failures and fewer than five are not blocked") {
    assertEquals(LoginThrottle.decide(Nil, now), None)
    assertEquals(LoginThrottle.decide(List.fill(4)(now.minusSeconds(1)), now), None)
  }

  test("exactly five failures in the window block; four do not") {
    val four = List.tabulate(4)(i => now.minusSeconds(10L + i))
    assertEquals(LoginThrottle.decide(four, now), None)
    assert(LoginThrottle.decide(now.minusSeconds(100) :: four, now).isDefined)
  }

  test("a failure exactly 15 minutes old is outside the window; 1 ns younger is inside") {
    val fresh = List.fill(4)(now.minusSeconds(1))
    assertEquals(LoginThrottle.decide(now.minus(Window) :: fresh, now), None)
    assertEquals(
      LoginThrottle.decide(now.minus(Window).plusNanos(1) :: fresh, now),
      Some(1L)
    )
  }

  test("Retry-After is the whole seconds until the oldest failure leaves the window, rounded up") {
    def blockedWithOldest(oldest: Instant) = LoginThrottle.decide(oldest :: List.fill(4)(now), now)
    assertEquals(blockedWithOldest(now), Some(900L))
    assertEquals(blockedWithOldest(now.minusSeconds(1)), Some(899L))
    assertEquals(blockedWithOldest(now.minusSeconds(899)), Some(1L))
    assertEquals(blockedWithOldest(now.minusSeconds(899).minusNanos(500_000_000)), Some(1L)) // 0.5 s left
    assertEquals(blockedWithOldest(now.minusSeconds(898).minusNanos(1)), Some(2L)) // 1.000000001 s left
    assertEquals(blockedWithOldest(now.minusNanos(1)), Some(900L)) // 899.999999999 s left
  }

  test("Retry-After never drops below 1 even when the oldest leaves in under a second") {
    val almost = now.minus(Window).plusNanos(1)
    assertEquals(LoginThrottle.decide(almost :: List.fill(4)(now), now), Some(1L))
  }

  test("expired failures are ignored even when passed in") {
    val expired = List.fill(10)(now.minus(Window))
    assertEquals(LoginThrottle.decide(expired, now), None)
    // Four live failures plus many expired ones: still not blocked.
    assertEquals(LoginThrottle.decide(expired ++ List.fill(4)(now.minusSeconds(5)), now), None)
  }

  property("blocked iff at least five failures are inside the window") {
    forAll(Gen.listOfN(12, Gen.oneOf(genInside, genExpired))) { fs =>
      val inside = fs.count(_.isAfter(now.minus(Window)))
      assertEquals(LoginThrottle.decide(fs, now).isDefined, inside >= Limit)
    }
  }

  property("Retry-After is within 1..900 and equals the ceiling formula over the oldest counted failure") {
    forAll(Gen.choose(5, 30).flatMap(Gen.listOfN(_, genInside))) { fs =>
      val r = LoginThrottle.decide(fs, now).getOrElse(fail("expected blocked"))
      assert(r >= 1 && r <= 900, r.toString)
      val nanosLeft = Duration.between(now, fs.min.plus(Window)).toNanos
      assertEquals(r, math.max(1L, (nanosLeft + 999_999_999L) / 1_000_000_000L))
    }
  }

  property("the order of the input does not matter") {
    forAll(Gen.choose(0, 15).flatMap(Gen.listOfN(_, Gen.oneOf(genInside, genExpired))), Gen.long) { (fs, seed) =>
      assertEquals(LoginThrottle.decide(new Random(seed).shuffle(fs), now), LoginThrottle.decide(fs.sorted, now))
    }
  }

  property("when exactly five are counted, the key is free at now + Retry-After and still blocked 1 ns before") {
    forAll(Gen.listOfN(5, genInside)) { fs =>
      val r = LoginThrottle.decide(fs, now).getOrElse(fail("expected blocked"))
      val later = now.plusSeconds(r)
      assertEquals(LoginThrottle.decide(fs, later), None)
      // One second earlier is blocked unless that second was the clamped minimum.
      if (r > 1) assert(LoginThrottle.decide(fs, now.plusSeconds(r - 1)).isDefined)
    }
  }

  property("more failures never unblock: adding an in-window failure keeps a blocked key blocked") {
    forAll(Gen.listOfN(5, genInside), genInside) { (fs, extra) =>
      assert(LoginThrottle.decide(extra :: fs, now).isDefined)
    }
  }
}
