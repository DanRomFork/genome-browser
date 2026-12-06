package genomebrowser.cli.accounts

import cats.effect.std.{Console, Env}
import cats.effect.{Clock, ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import genomebrowser.cli.{CliDatabase, ExitCodes}
import genomebrowser.db.accounts.{AdminAccounts, InviteResult, ResetLinkResult}
import genomebrowser.domain.accounts.EmailAddress

import java.time.Instant
import java.time.temporal.ChronoUnit

object InviteCommand {
  val command: Command[IO[ExitCode]] =
    Command("invite", "Manage sign-up invites") {
      Opts.subcommand("create", "Create an invite link for an email address") {
        Opts.option[String]("email", "Email address the invite is for").map(run(_))
      }
    }

  def run(email: String)(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      AccountCommands.parseEmail(email).flatMap {
        case None        => ExitCodes.InvalidInput.pure[IO]
        case Some(valid) =>
          SiteUrl.load[IO].flatMap { siteUrl =>
            CliDatabase.use(xa => execute(valid, AdminAccounts.database[IO](xa, AccountCommands.now), siteUrl))
          }
      }
    }

  def execute(email: EmailAddress, admin: AdminAccounts[IO], siteUrl: SiteUrl)(implicit c: Console[IO]): IO[ExitCode] =
    admin.createInvite(email).flatMap {
      case InviteResult.Issued(issued) =>
        c.errorln(s"invite for ${email.value} expires ${AccountCommands.instant(issued.expiresAt)}") *>
          c.println(siteUrl.inviteLink(issued.token)).as(ExitCodes.Success)
      case InviteResult.EmailInUse =>
        c.errorln(s"An active account already uses ${email.value}").as(ExitCodes.Conflict)
    }
}

object ResetLinkCommand {
  val command: Command[IO[ExitCode]] =
    Command("reset-link", "Manage password reset links") {
      Opts.subcommand("create", "Create a password reset link for an account") {
        Opts.option[String]("email", "Email address of the account").map(run(_))
      }
    }

  def run(email: String)(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      AccountCommands.parseEmail(email).flatMap {
        case None        => ExitCodes.InvalidInput.pure[IO]
        case Some(valid) =>
          SiteUrl.load[IO].flatMap { siteUrl =>
            CliDatabase.use(xa => execute(valid, AdminAccounts.database[IO](xa, AccountCommands.now), siteUrl))
          }
      }
    }

  def execute(email: EmailAddress, admin: AdminAccounts[IO], siteUrl: SiteUrl)(implicit c: Console[IO]): IO[ExitCode] =
    admin.createResetLink(email).flatMap {
      case ResetLinkResult.Issued(issued) =>
        c.errorln(s"reset link for ${email.value} expires ${AccountCommands.instant(issued.expiresAt)}") *>
          c.println(siteUrl.resetLink(issued.token)).as(ExitCodes.Success)
      case ResetLinkResult.NoSuchUser =>
        c.errorln(s"No active account uses ${email.value}").as(ExitCodes.NotFound)
    }
}

object UserListCommand {
  val command: Command[IO[ExitCode]] =
    Command("user", "Inspect accounts") {
      Opts.subcommand("list", "List all users as tab-separated values") {
        Opts.unit.map(_ => run)
      }
    }

  def run(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      CliDatabase.use(xa => execute(AdminAccounts.database[IO](xa, AccountCommands.now)))
    }

  def execute(admin: AdminAccounts[IO])(implicit c: Console[IO]): IO[ExitCode] =
    admin.listUsers.flatMap { users =>
      val header = List("id", "status", "email", "display_name", "created_at", "last_seen_at").mkString("\t")
      val rows = users.map { u =>
        List(
          u.id.value.toString,
          u.status,
          u.email.fold("-")(_.value),
          u.displayName.fold("-")(_.value),
          AccountCommands.instant(u.createdAt),
          u.lastSeenAt.fold("-")(AccountCommands.instant)
        ).mkString("\t")
      }
      (header :: rows).traverse_(c.println(_)).as(ExitCodes.Success)
    }
}

private[accounts] object AccountCommands {
  val now: IO[Instant] = Clock[IO].realTimeInstant.map(_.truncatedTo(ChronoUnit.MICROS))

  def instant(at: Instant): String = at.truncatedTo(ChronoUnit.SECONDS).toString

  def parseEmail(raw: String)(implicit c: Console[IO]): IO[Option[EmailAddress]] =
    EmailAddress.from(raw) match {
      case Right(email) => email.some.pure[IO]
      case Left(error)  => c.errorln(error.message).as(None)
    }

  /** Any unexpected failure (config, database) becomes exit code 1 with a one-line message on stderr. */
  def guarded(program: Console[IO] => IO[ExitCode]): IO[ExitCode] = {
    val console = Console.make[IO]
    program(console).handleErrorWith { e =>
      val message = Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getName)
      console.errorln(message.linesIterator.mkString(" ")).as(ExitCodes.Failure)
    }
  }
}
