package genomebrowser.domain.accounts

import java.time.{Duration, Instant}

object LoginThrottle {

  /** Some(seconds until the oldest counted failure leaves the window) when the key is blocked. */
  def decide(failuresInWindow: List[Instant], now: Instant): Option[Long] = {
    val cutoff = now.minus(AccountPolicy.LoginWindow)
    val counted = failuresInWindow.filter(_.isAfter(cutoff))
    if (counted.size < AccountPolicy.MaxFailedLogins) None
    else {
      val wait = Duration.between(now, counted.min.plus(AccountPolicy.LoginWindow))
      Some(math.max(1L, wait.getSeconds + (if (wait.getNano > 0) 1L else 0L)))
    }
  }
}
