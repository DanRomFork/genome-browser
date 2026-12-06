package genomebrowser.domain.accounts

import java.time.Duration

object AccountPolicy {
  val SessionIdleTimeout: Duration = Duration.ofDays(30)
  val SessionTouchInterval: Duration = Duration.ofHours(1)
  val TokenLifetime: Duration = Duration.ofDays(7)
  val LoginWindow: Duration = Duration.ofMinutes(15)
  val MaxFailedLogins: Int = 5
  val NewPasswordMin: Int = 12
  val NewPasswordMax: Int = 256
  val PasswordAttemptMax: Int = 1024
  val DisplayNameMax: Int = 60
}
