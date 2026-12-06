package genomebrowser.cli.accounts

import cats.effect.{ExitCode, IO}
import com.monovore.decline.{Command, Opts}
import munit.FunSuite

class AccountCommandsDecliningSuite extends FunSuite {
  private val main: Command[IO[ExitCode]] =
    Command("genome-browser", "test")(
      Opts
        .subcommand(InviteCommand.command)
        .orElse(Opts.subcommand(ResetLinkCommand.command))
        .orElse(Opts.subcommand(UserListCommand.command))
    )

  test("invite create --email parses")(assert(main.parse(List("invite", "create", "--email", "a@b.org")).isRight))
  test("reset-link create --email parses")(
    assert(main.parse(List("reset-link", "create", "--email", "a@b.org")).isRight)
  )
  test("user list parses")(assert(main.parse(List("user", "list")).isRight))

  test("invite create without --email is a usage error naming email") {
    val help = main.parse(List("invite", "create")).left.toOption.get
    assert(help.toString.contains("email"), help.toString)
  }
  test("reset-link create without --email is a usage error naming email") {
    val help = main.parse(List("reset-link", "create")).left.toOption.get
    assert(help.toString.contains("email"), help.toString)
  }
  test("invite without a subcommand is a usage error")(assert(main.parse(List("invite")).isLeft))
  test("extra positional arguments are usage errors") {
    assert(main.parse(List("invite", "create", "--email", "a@b.org", "extra")).isLeft)
    assert(main.parse(List("reset-link", "create", "--email", "a@b.org", "extra")).isLeft)
    assert(main.parse(List("user", "list", "extra")).isLeft)
  }
  test("user list rejects an --email flag")(assert(main.parse(List("user", "list", "--email", "a@b.org")).isLeft))
  test("unknown subcommands are usage errors") {
    assert(main.parse(List("invite", "delete", "--email", "a@b.org")).isLeft)
    assert(main.parse(List("user", "remove")).isLeft)
    assert(main.parse(List("users", "list")).isLeft)
  }
}
