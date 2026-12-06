package genomebrowser.cli

import cats.effect.ExitCode

object ExitCodes {
  val Success: ExitCode = ExitCode.Success
  val Failure: ExitCode = ExitCode.Error
  val InvalidInput: ExitCode = ExitCode(2)
  val Conflict: ExitCode = ExitCode(3)
  val NotFound: ExitCode = ExitCode(4)
}
