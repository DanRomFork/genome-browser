package genomebrowser.cli.register

import cats.effect.{ExitCode, IO}
import com.monovore.decline.{Command, Opts}
import munit.FunSuite

class DecliningSuite extends FunSuite {
  private val main: Command[IO[ExitCode]] =
    Command("genome-browser", "test")(Opts.subcommand(RegisterAssemblyCommand.command))

  test("register-assembly <dir> parses") {
    assert(main.parse(List("register-assembly", "/data/GCF_000000001.1/ncbi-refseq-test1")).isRight)
  }

  test("a missing directory argument is a usage error naming the argument") {
    val help = main.parse(List("register-assembly")).left.toOption.get
    assert(help.errors.nonEmpty)
    assert(help.toString.contains("set-dir"), help.toString)
  }

  test("an extra argument is a usage error") {
    assert(main.parse(List("register-assembly", "a", "b")).isLeft)
  }

  test("an unknown subcommand is a usage error") {
    assert(main.parse(List("frobnicate", "/x")).isLeft)
  }

  test("no subcommand is a usage error") {
    assert(main.parse(Nil).isLeft)
  }
}
