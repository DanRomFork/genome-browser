package genomebrowser.cli.register

import cats.effect.ExitCode

object ExitCodes {
  val Registered: ExitCode = ExitCode.Success
  val Failure: ExitCode = ExitCode.Error
  val InvalidDirectory: ExitCode = ExitCode(2)
  val Conflict: ExitCode = ExitCode(3)
}
