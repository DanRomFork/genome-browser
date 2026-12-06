package genomebrowser.cli.register

import cats.effect.std.{Console, Env}
import cats.effect.{ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import genomebrowser.cli.{CliDatabase, ExitCodes}
import genomebrowser.db.DbConfig
import genomebrowser.db.catalog.{CatalogRegistrar, RegistrationResult}
import genomebrowser.domain.catalog.AssemblyRegistration

import java.nio.file.Path

object RegisterAssemblyCommand {

  val command: Command[IO[ExitCode]] =
    Command("register-assembly", "Register an imported annotation set (and its assembly) in the catalog") {
      Opts.argument[Path]("set-dir").map(run(_))
    }

  /** Loads DB config from the environment, validates the directory, then migrates and registers. */
  def run(setDir: Path)(implicit env: Env[IO]): IO[ExitCode] = {
    implicit val console: Console[IO] = Console.make[IO]
    val program = for {
      _ <- DbConfig.load[IO] // fail on bad config before reading the directory
      read <- ImportDirectory.read(setDir)
      code <- finish(read) { registration =>
        CliDatabase.use(xa => register(registration, CatalogRegistrar.database[IO](xa)))
      }
    } yield code
    program.handleErrorWith(unexpected)
  }

  def execute(setDir: Path, registrar: CatalogRegistrar[IO])(implicit c: Console[IO]): IO[ExitCode] =
    ImportDirectory
      .read(setDir)
      .flatMap(read => finish(read)(register(_, registrar)))
      .handleErrorWith(unexpected)

  private def finish(read: Either[List[String], AssemblyRegistration])(
      register: AssemblyRegistration => IO[ExitCode]
  )(implicit c: Console[IO]): IO[ExitCode] =
    read match {
      case Left(problems)      => problems.traverse_(c.errorln(_)).as(ExitCodes.InvalidInput)
      case Right(registration) => register(registration)
    }

  private def register(registration: AssemblyRegistration, registrar: CatalogRegistrar[IO])(implicit
      c: Console[IO]
  ): IO[ExitCode] = {
    val accession = registration.accession.value
    val set = registration.annotationSet.id.value
    registrar.register(registration).flatMap {
      case RegistrationResult.Registered(newAssembly, isDefault, sequenceCount) =>
        val default = if (isDefault) "default" else "not default"
        val detail =
          if (newAssembly) s"new assembly, $sequenceCount sequences, $default" else s"existing assembly, $default"
        c.println(s"registered $accession $set ($detail)").as(ExitCodes.Success)
      case RegistrationResult.AlreadyRegistered =>
        c.println(s"already registered $accession $set; nothing changed").as(ExitCodes.Success)
      case RegistrationResult.Conflict(reason) =>
        c.errorln(reason.message).as(ExitCodes.Conflict)
    }
  }

  private def unexpected(e: Throwable)(implicit c: Console[IO]): IO[ExitCode] = {
    val message = Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getName)
    c.errorln(message.linesIterator.mkString(" ")).as(ExitCodes.Failure)
  }
}
