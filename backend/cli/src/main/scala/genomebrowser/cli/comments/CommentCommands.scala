package genomebrowser.cli.comments

import cats.effect.std.{Console, Env}
import cats.effect.{ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import genomebrowser.cli.accounts.AccountCommands
import genomebrowser.cli.{CliDatabase, ExitCodes}
import genomebrowser.db.accounts.{Argon2Params, Argon2PasswordHasher, E2eSeed, SeededUser}
import genomebrowser.db.comments.{CommentAdmin, HideCommentResult}
import genomebrowser.domain.accounts.{DisplayName, EmailAddress}
import genomebrowser.domain.comments.{CommentId, ThreadStatus}
import io.circe.Json

import java.util.UUID

object CommentCommand {
  val command: Command[IO[ExitCode]] =
    Command("comment", "Moderate comments") {
      Opts.subcommand("hide", "Hide a comment; the thread is hidden too when no visible comment is left") {
        Opts.option[String]("id", "Id of the comment").map(run(_))
      }
    }

  def run(id: String)(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      parseId(id).flatMap {
        case None        => ExitCodes.InvalidInput.pure[IO]
        case Some(valid) => CliDatabase.use(xa => execute(valid, CommentAdmin.database[IO](xa, AccountCommands.now)))
      }
    }

  // Canonical form only, like the API's path parameters.
  private def parseId(raw: String)(implicit c: Console[IO]): IO[Option[CommentId]] =
    Either
      .catchOnly[IllegalArgumentException](UUID.fromString(raw))
      .toOption
      .filter(_.toString == raw.toLowerCase)
      .map(CommentId(_)) match {
      case some @ Some(_) => IO.pure(some)
      case None           => c.errorln(s"Not a comment id (expected a UUID): $raw").as(None)
    }

  def execute(id: CommentId, admin: CommentAdmin[IO])(implicit c: Console[IO]): IO[ExitCode] =
    admin.hide(id).flatMap {
      case HideCommentResult.Hidden(thread) =>
        c.errorln(s"comment ${id.value} hidden; thread is now ${label(thread)}").as(ExitCodes.Success)
      case HideCommentResult.AlreadyHidden(thread) =>
        c.errorln(s"comment ${id.value} already hidden; thread is ${label(thread)}").as(ExitCodes.Success)
      case HideCommentResult.IsDeleted =>
        c.errorln(s"Comment ${id.value} is deleted and stays deleted").as(ExitCodes.Conflict)
      case HideCommentResult.NotFound =>
        c.errorln(s"No comment with id ${id.value}").as(ExitCodes.NotFound)
    }

  private def label(status: ThreadStatus): String = status.dbValue
}

object SeedE2eCommand {
  val FlagName = "E2E_SEED"

  private val Users: List[(String, String)] =
    List("alice@e2e.test" -> "Alice (e2e)", "bob@e2e.test" -> "Bob (e2e)")

  val command: Command[IO[ExitCode]] =
    Command(
      "seed-e2e",
      s"Create the test users and sessions for the browser tests and print them as JSON. Refuses unless $FlagName=1 and the database has no users."
    )(Opts.unit.map(_ => run))

  def run(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      env.get(FlagName).flatMap {
        case Some("1") =>
          Argon2PasswordHasher.create[IO](Argon2Params.Production).flatMap { hasher =>
            CliDatabase.use(xa => execute(E2eSeed.database[IO](xa, hasher, AccountCommands.now)))
          }
        case _ =>
          c.errorln(s"seed-e2e creates accounts with known credentials, so it only runs with $FlagName=1 set")
            .as(ExitCodes.InvalidInput)
      }
    }

  def execute(seed: E2eSeed[IO])(implicit c: Console[IO]): IO[ExitCode] =
    IO.fromEither(users).flatMap(seed.seed).flatMap {
      case None =>
        c.errorln("The database already has user accounts; nothing was seeded").as(ExitCodes.Conflict)
      case Some(seeded) =>
        c.println(json(seeded).noSpaces) *> c.errorln(s"seeded ${seeded.size} users").as(ExitCodes.Success)
    }

  private def users: Either[Throwable, List[(EmailAddress, DisplayName)]] =
    Users.traverse { case (email, name) =>
      (EmailAddress.from(email), DisplayName.from(name)).tupled.leftMap(e => new IllegalStateException(e.message))
    }

  def json(seeded: List[SeededUser]): Json =
    Json.obj(
      "users" -> Json.arr(
        seeded.map { u =>
          Json.obj(
            "email" -> Json.fromString(u.email.value),
            "display_name" -> Json.fromString(u.displayName.value),
            "password" -> Json.fromString(u.password),
            "session" -> Json.fromString(u.session.value)
          )
        }*
      )
    )
}
