package genomebrowser.domain

import java.time.{Duration, Instant}

/** At most `max` events in any rolling `window`. */
final case class SlidingWindowLimit(max: Int, window: Duration) {
  require(max > 0 && !window.isNegative && !window.isZero, "max and window must be positive")

  /** Some(seconds until the oldest counted event leaves the window) when no further event is allowed. */
  def decide(events: List[Instant], now: Instant): Option[Long] = {
    val cutoff = now.minus(window)
    val counted = events.filter(_.isAfter(cutoff))
    if (counted.size < max) None
    else {
      val wait = Duration.between(now, counted.min.plus(window))
      Some(math.max(1L, wait.getSeconds + (if (wait.getNano > 0) 1L else 0L)))
    }
  }
}
