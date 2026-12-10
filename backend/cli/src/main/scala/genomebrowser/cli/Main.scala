package genomebrowser.cli

import cats.effect.{ExitCode, IO}
import com.monovore.decline.Opts
import com.monovore.decline.effect.CommandIOApp
import genomebrowser.cli.accounts.{InviteCommand, ResetLinkCommand, UserListCommand}
import genomebrowser.cli.comments.{CommentCommand, SeedE2eCommand}
import genomebrowser.cli.demo.SeedDemoCommand
import genomebrowser.cli.register.RegisterAssemblyCommand

object Main
    extends CommandIOApp(
      name = "genome-browser",
      header = "Genome Browser maintenance commands"
    ) {
  override def main: Opts[IO[ExitCode]] =
    Opts
      .subcommand(RegisterAssemblyCommand.command)
      .orElse(Opts.subcommand(InviteCommand.command))
      .orElse(Opts.subcommand(ResetLinkCommand.command))
      .orElse(Opts.subcommand(UserListCommand.command))
      .orElse(Opts.subcommand(CommentCommand.command))
      .orElse(Opts.subcommand(SeedE2eCommand.command))
      .orElse(Opts.subcommand(SeedDemoCommand.command))
}
