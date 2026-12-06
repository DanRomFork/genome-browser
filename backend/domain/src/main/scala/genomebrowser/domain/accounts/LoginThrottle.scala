package genomebrowser.domain.accounts

import genomebrowser.domain.SlidingWindowLimit

import java.time.Instant

object LoginThrottle {

  private val Limit = SlidingWindowLimit(AccountPolicy.MaxFailedLogins, AccountPolicy.LoginWindow)

  /** Some(seconds until the oldest counted failure leaves the window) when the key is blocked. */
  def decide(failuresInWindow: List[Instant], now: Instant): Option[Long] = Limit.decide(failuresInWindow, now)
}
