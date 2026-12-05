package genomebrowser.cli

import cats.effect.{ExitCode, IO}
import com.monovore.decline.Opts
import com.monovore.decline.effect.CommandIOApp

object Main
    extends CommandIOApp(
      name = "genomebrowser-cli",
      header = "Genome Browser maintenance commands"
    ) {
  override def main: Opts[IO[ExitCode]] = Opts.unit.map(_ => IO.pure(ExitCode.Success))
}
