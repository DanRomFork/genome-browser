package genomebrowser.cli.demo

import cats.data.NonEmptyList
import cats.effect.std.{Console, Env}
import cats.effect.{ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Opts}
import genomebrowser.cli.accounts.{AccountCommands, SiteUrl}
import genomebrowser.cli.{CliDatabase, ExitCodes}
import genomebrowser.db.accounts.{AccountService, Argon2Params, Argon2PasswordHasher}
import genomebrowser.db.annotation.{AnnotationFiles, AnnotationIndexes, AnnotationReadError}
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.catalog.{Accession, Assembly}

import java.nio.file.{Path, Paths}
import java.time.Instant
import java.time.temporal.ChronoUnit

object SeedDemoCommand {

  private val DefaultDataDir = "/data"

  val command: Command[IO[ExitCode]] =
    Command(
      "seed-demo",
      "Fill the registered assemblies with demo discussions (fictional people, comments, edits, a hidden and a deleted comment, a deleted account). Safe to run again."
    ) {
      (
        Opts
          .options[String]("assembly", "Accession to seed; repeat for several. Default: every registered assembly")
          .orNone,
        Opts
          .option[Path]("data-dir", s"Directory with the imported annotation files (default $DefaultDataDir)")
          .withDefault(Paths.get(DefaultDataDir))
      ).mapN(run(_, _))
    }

  def run(assemblies: Option[NonEmptyList[String]], dataDir: Path)(implicit env: Env[IO]): IO[ExitCode] =
    AccountCommands.guarded { console =>
      implicit val c: Console[IO] = console
      parseAccessions(assemblies).flatMap {
        case Left(code)        => IO.pure(code)
        case Right(accessions) =>
          SiteUrl.load[IO].flatMap { siteUrl =>
            Argon2PasswordHasher.create[IO](Argon2Params.Production).flatMap { hasher =>
              CliDatabase.use { xa =>
                for {
                  realNow <- AccountCommands.now
                  clock <- DemoClock.at(realNow)
                  accounts <- AccountService.database[IO](xa, hasher, clock.now)
                  code <- execute(
                    accessions,
                    dataDir,
                    realNow,
                    CatalogRepository.database[IO](xa),
                    DemoServices.database(xa, accounts, clock, _),
                    siteUrl
                  )
                } yield code
              }
            }
          }
      }
    }

  private def parseAccessions(
      raw: Option[NonEmptyList[String]]
  )(implicit c: Console[IO]): IO[Either[ExitCode, Option[NonEmptyList[Accession]]]] =
    raw match {
      case None         => IO.pure(Right(None))
      case Some(values) =>
        val parsed = values.map(v => Accession.from(v).leftMap(e => s"$v: ${e.message}"))
        parsed.toList.collect { case Left(m) => m }.traverse_(c.errorln).as {
          parsed.traverse(_.toValidated).toEither.leftMap(_ => ExitCodes.InvalidInput).map(Some(_))
        }
    }

  /** Preflight (resolve, read the annotation, plan) writes nothing; then each assembly is seeded. `services` is built
    * once the annotation indexes exist, so the comment service verifies seeded feature contexts against the same
    * indexes the plan was made from.
    */
  def execute(
      assemblies: Option[NonEmptyList[Accession]],
      dataDir: Path,
      realNow: Instant,
      catalog: CatalogRepository[IO],
      services: AnnotationIndexes[IO] => DemoServices,
      siteUrl: SiteUrl
  )(implicit c: Console[IO]): IO[ExitCode] =
    resolve(assemblies, catalog).flatMap {
      case Left(code)     => IO.pure(code)
      case Right(targets) =>
        targets.traverse(preflight(_, dataDir)).flatMap { prepared =>
          val errors = prepared.collect { case Left(e) => e }
          if (errors.nonEmpty)
            errors
              .traverse_(e => c.errorln(e._2))
              .as(if (errors.exists(_._1 == ExitCodes.Failure)) ExitCodes.Failure else ExitCodes.NotFound)
          else seedAll(prepared.flatMap(_.toOption), realNow, services, siteUrl)
        }
    }

  private def resolve(
      requested: Option[NonEmptyList[Accession]],
      catalog: CatalogRepository[IO]
  )(implicit c: Console[IO]): IO[Either[ExitCode, List[Assembly]]] =
    requested match {
      case None =>
        catalog.listAssemblies.flatMap {
          case Nil =>
            c.errorln("No assembly is registered; import one first (import.sh), then run seed-demo again")
              .as(Left(ExitCodes.NotFound))
          case all => IO.pure(Right(all))
        }
      case Some(accessions) =>
        accessions.toList.distinct.traverse(a => catalog.findAssembly(a).map(a -> _)).flatMap { found =>
          val missing = found.collect { case (a, None) => a }
          if (missing.isEmpty) IO.pure(Right(found.flatMap(_._2)))
          else
            missing
              .traverse_(a => c.errorln(s"No registered assembly ${a.value}; import it first (import.sh)"))
              .as(Left(ExitCodes.NotFound))
        }
    }

  private def preflight(
      assembly: Assembly,
      dataDir: Path
  ): IO[Either[(ExitCode, String), (DemoPlan, AnnotationIndex)]] = {
    val acc = assembly.accession
    assembly.defaultSet match {
      case None      => IO.pure(Left(ExitCodes.Failure -> s"${acc.value} has no default annotation set"))
      case Some(set) =>
        AnnotationFiles.read[IO](dataDir, acc, set.id).map {
          case Left(e @ (_: AnnotationReadError.NotImported | _: AnnotationReadError.Missing)) =>
            Left(
              ExitCodes.NotFound ->
                s"${acc.value}: ${e.message}. Check --data-dir (default $DefaultDataDir, the data mount)"
            )
          case Left(e)      => Left(ExitCodes.Failure -> s"${acc.value}: ${e.message}")
          case Right(index) =>
            DemoPlan
              .build(assembly, index)
              .bimap(es => ExitCodes.Failure -> es.map(e => s"${acc.value}: $e").mkString("\n"), _ -> index)
        }
    }
  }

  private def seedAll(
      prepared: List[(DemoPlan, AnnotationIndex)],
      realNow: Instant,
      services: AnnotationIndexes[IO] => DemoServices,
      siteUrl: SiteUrl
  )(implicit c: Console[IO]): IO[ExitCode] = {
    val indexes = prepared.map { case (plan, index) =>
      (plan.assembly.accession, plan.set.id) -> index
    }.toMap
    val seeder = new DemoSeeder(services(AnnotationIndexes.fixed[IO](indexes)))
    val base = realNow.truncatedTo(ChronoUnit.MINUTES).minus(DemoScript.Span.toMinutes, ChronoUnit.MINUTES)
    prepared
      .traverse { case (plan, _) =>
        val acc = plan.assembly.accession.value
        plan.skipped.traverse_ { case (key, reason) => c.errorln(s"warning: $acc: scenario $key skipped: $reason") } *>
          seeder
            .seed(
              plan,
              base,
              (t, outcome) =>
                c.errorln(s"$acc ${t.scenario}: ${describe(outcome)}") *>
                  (outcome match {
                    case _: ScenarioOutcome.Conflict => IO.unit
                    case _ => c.println(List(siteUrl.threadLink(t.request.id), acc, t.locus, t.title).mkString("	"))
                  })
            )
            .flatMap { results =>
              c.errorln(summary(acc, results))
                .as(results.exists(_._2.isInstanceOf[ScenarioOutcome.Conflict]))
            }
      }
      .map(conflicts => if (conflicts.exists(identity)) ExitCodes.Conflict else ExitCodes.Success)
  }

  private def describe(outcome: ScenarioOutcome): String = outcome match {
    case ScenarioOutcome.Created      => "created"
    case ScenarioOutcome.AlreadyThere => "already there"
    case ScenarioOutcome.Conflict(r)  => s"conflict: $r"
  }

  // Counts what the finished scenarios contain; a scenario that stopped at a conflict is only counted as a conflict.
  private def summary(acc: String, results: List[(PlannedThread, ScenarioOutcome)]): String = {
    val complete = results.collect { case (t, o) if !o.isInstanceOf[ScenarioOutcome.Conflict] => t }
    val events = complete.flatMap(_.events)
    val created = results.count(_._2 == ScenarioOutcome.Created)
    val conflicts = results.size - complete.size
    val counts = List(
      s"${complete.size} threads ($created new)",
      s"${complete.size + events.count(_.isInstanceOf[PlannedEvent.Reply])} comments",
      s"${events.count(_.isInstanceOf[PlannedEvent.Edit])} edits",
      s"${events.count(_.isInstanceOf[PlannedEvent.Hide])} hidden",
      s"${events.count(_.isInstanceOf[PlannedEvent.Delete])} deleted",
      s"${events.count(_.isInstanceOf[PlannedEvent.DeleteAccount])} deleted account"
    ) ++ Option.when(conflicts > 0)(s"$conflicts conflict")
    s"$acc: ${counts.mkString(", ")}"
  }
}
