package genomebrowser.cli.register

import cats.data.Validated
import cats.effect.IO
import cats.syntax.all.*
import genomebrowser.domain.catalog.{AssemblyRegistration, DataLayout}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

/** Reads and checks an import directory written by import.sh: `<data>/<accession>/<set-id>`. */
object ImportDirectory {
  private val MaxProblemsPerFile = 20

  private type V[A] = Validated[List[String], A]

  def read(setDir: Path): IO[Either[List[String], AssemblyRegistration]] =
    IO.blocking(readBlocking(setDir.toAbsolutePath.normalize))

  private def readBlocking(setDir: Path): Either[List[String], AssemblyRegistration] =
    Option(setDir.getParent) match {
      case None               => Left(List(s"$setDir has no parent directory"))
      case Some(accessionDir) => readIn(setDir, accessionDir).toEither
    }

  private def readIn(setDir: Path, accessionDir: Path): V[AssemblyRegistration] = {
    val sequenceDir = accessionDir.resolve(DataLayout.SequenceDir)
    val SeqFiles = DataLayout.SequenceFiles
    val SetFiles = DataLayout.AnnotationFiles

    val presence: V[Unit] =
      (List(SeqFiles.Fasta, SeqFiles.Gzi, SeqFiles.AssemblyReport).map(f => exists(sequenceDir.resolve(f))) ++
        List(SetFiles.Gff, SetFiles.Tbi, SetFiles.TrixIx, SetFiles.TrixIxx).map(f =>
          exists(setDir.resolve(f))
        )).sequence_

    val assembly = parsed(sequenceDir, SeqFiles.AssemblyInfo)(ImportFiles.parseKeyValues(_, ImportFiles.AssemblyKeys))
    val manifest = parsed(setDir, SetFiles.Manifest)(ImportFiles.parseKeyValues(_, ImportFiles.ManifestKeys))
    val fai = parsed(sequenceDir, SeqFiles.Fai)(ImportFiles.parseFai)
    val aliasText = readFile(sequenceDir.resolve(SeqFiles.Aliases))
    val sequences: V[(List[(String, Long)], List[List[String]])] =
      (fai, aliasText).tupled.andThen { case (f, text) =>
        capped(SeqFiles.Aliases, ImportFiles.parseAliases(text, f.map(_._1))).map(f -> _)
      }

    // Directory-name checks run whenever both key-value files parse, even if other files are broken.
    val infos = (assembly, manifest).tupled.andThen { case (a, m) =>
      directoryChecks(setDir, accessionDir, a, m).map(_ => (a, m))
    }

    (presence, infos, sequences).tupled.andThen { case (_, (a, m), (f, al)) =>
      Validated.fromEither(ImportFiles.toRegistration(a, m, f, al).left.map(cap("registration", _)))
    }
  }

  private def directoryChecks(
      setDir: Path,
      accessionDir: Path,
      assembly: Map[String, String],
      manifest: Map[String, String]
  ): V[Unit] = {
    val set = setDir.getFileName.toString
    val parent = accessionDir.getFileName.toString
    val problems = List(
      Option.when(manifest("annotation_set") != set)(
        s"directory name '$set' does not match annotation_set '${ImportFiles.clip(manifest("annotation_set"))}' in manifest.tsv"
      ),
      Option.when(manifest("accession") != parent)(
        s"parent directory name '$parent' does not match accession '${ImportFiles.clip(manifest("accession"))}' in manifest.tsv"
      ),
      Option.when(assembly("accession") != parent)(
        s"parent directory name '$parent' does not match accession '${ImportFiles.clip(assembly("accession"))}' in assembly.tsv"
      )
    ).flatten
    if (problems.isEmpty) Validated.valid(()) else Validated.invalid(problems)
  }

  private def nonEmptyFile(p: Path): Boolean = Files.isRegularFile(p) && Files.size(p) > 0

  private def exists(p: Path): V[Unit] =
    Either.catchNonFatal(nonEmptyFile(p)).fold(unreadable(p, _), ok => if (ok) Validated.valid(()) else missing(p))

  private def missing[A](p: Path): V[A] = Validated.invalid(List(s"missing or empty file: $p"))

  private def unreadable[A](p: Path, e: Throwable): V[A] = {
    val reason = ImportFiles.clip(Option(e.getMessage).getOrElse(e.getClass.getName))
    Validated.invalid(List(s"unreadable file: $p: $reason"))
  }

  private def readFile(p: Path): V[String] =
    Either.catchNonFatal(if (nonEmptyFile(p)) Some(Files.readString(p, StandardCharsets.UTF_8)) else None) match {
      case Left(e)           => unreadable(p, e)
      case Right(None)       => missing(p)
      case Right(Some(text)) => Validated.valid(text)
    }

  private def parsed[A](dir: Path, name: String)(parse: String => Either[List[String], A]): V[A] =
    readFile(dir.resolve(name)).andThen(text => capped(name, parse(text)))

  private def capped[A](file: String, e: Either[List[String], A]): V[A] =
    Validated.fromEither(e.left.map(ps => cap(file, ps.map(m => s"$file: $m"))))

  private def cap(file: String, problems: List[String]): List[String] =
    if (problems.size <= MaxProblemsPerFile) problems
    else problems.take(MaxProblemsPerFile) :+ s"… and ${problems.size - MaxProblemsPerFile} more problems in $file"
}
