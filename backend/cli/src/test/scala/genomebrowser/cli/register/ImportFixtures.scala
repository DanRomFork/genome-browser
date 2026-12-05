package genomebrowser.cli.register

import cats.Show
import cats.effect.IO
import cats.effect.std.{Console, Env}

import java.nio.charset.Charset
import java.nio.file.{Files, Path}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

/** Text of the import files for test/fixtures/tiny, plus helpers to lay them out on disk. */
object ImportFixtures {
  val AccNo = "GCF_000000001.1"
  val SetId = "ncbi-refseq-test1"

  val fai: String =
    "NC_000001.1\t5000\t64\t80\t81\nNC_000002.1\t3000\t5200\t80\t81\nNW_000003.1\t800\t8300\t80\t81\n"

  val aliases: String =
    "NC_000001.1\t1\tCM900001.1\tchr1\nNC_000002.1\t2\tCM900002.1\tchr2\nNW_000003.1\tscaffold3\tJAAAAA900003.1\n"

  def assemblyTsv(accession: String = AccNo): String =
    s"format\t1\naccession\t$accession\nassembly_name\tspike\norganism\tSpikeus testensis\n" +
      "taxon_id\t900000\nsource\tNCBI RefSeq\nfasta_md5\t0123456789abcdef0123456789abcdef\n"

  def manifestTsv(accession: String = AccNo, set: String = SetId, release: String = "TEST1"): String =
    s"format\t1\naccession\t$accession\nannotation_set\t$set\nannotation_source\tNCBI RefSeq\n" +
      s"annotation_release\t$release\ngff_md5\t0123456789abcdef0123456789abcdef\n"

  val assemblyMap: Map[String, String] =
    ImportFiles.parseKeyValues(assemblyTsv(), ImportFiles.AssemblyKeys).toOption.get
  val manifestMap: Map[String, String] =
    ImportFiles.parseKeyValues(manifestTsv(), ImportFiles.ManifestKeys).toOption.get

  /** Directory contents to write; an entry's text is written as is, so "" gives an empty file. */
  final case class Layout(files: Map[String, String]) {
    def without(rel: String): Layout = copy(files = files - rel)
    def `with`(rel: String, text: String): Layout = copy(files = files.updated(rel, text))
  }

  /** Paths relative to the accession directory. */
  def validLayout(set: String = SetId, release: String = "TEST1"): Layout = Layout(
    Map(
      "sequence/genomic.fna.gz" -> "x",
      "sequence/genomic.fna.gz.fai" -> fai,
      "sequence/genomic.fna.gz.gzi" -> "x",
      "sequence/aliases.txt" -> aliases,
      "sequence/assembly.tsv" -> assemblyTsv(),
      "sequence/assembly_report.txt" -> "x",
      s"$set/genes.gff.gz" -> "x",
      s"$set/genes.gff.gz.tbi" -> "x",
      s"$set/trix/genes.gff.gz.ix" -> "x",
      s"$set/trix/genes.gff.gz.ixx" -> "x",
      s"$set/manifest.tsv" -> manifestTsv(set = set, release = release)
    )
  )

  /** Writes a layout under `<root>/<accession>` and returns the set directory. */
  def write(root: Path, layout: Layout, accession: String = AccNo, set: String = SetId): Path = {
    val acc = root.resolve(accession)
    layout.files.foreach { case (rel, text) =>
      val p = acc.resolve(rel)
      Files.createDirectories(p.getParent)
      Files.writeString(p, text)
    }
    Files.createDirectories(acc.resolve(set))
    acc.resolve(set)
  }

  /** Captures stdout and stderr lines. */
  final class TestConsole extends Console[IO] {
    private val out = new ConcurrentLinkedQueue[String]()
    private val err = new ConcurrentLinkedQueue[String]()
    def stdout: List[String] = out.asScala.toList
    def stderr: List[String] = err.asScala.toList

    override def readLineWithCharset(charset: Charset): IO[String] = IO.raiseError(new UnsupportedOperationException)
    override def print[A](a: A)(implicit S: Show[A]): IO[Unit] = IO(out.add(S.show(a))).void
    override def println[A](a: A)(implicit S: Show[A]): IO[Unit] = IO(out.add(S.show(a))).void
    override def error[A](a: A)(implicit S: Show[A]): IO[Unit] = IO(err.add(S.show(a))).void
    override def errorln[A](a: A)(implicit S: Show[A]): IO[Unit] = IO(err.add(S.show(a))).void
  }

  def fakeEnv(vars: Map[String, String]): Env[IO] =
    new Env[IO] {
      override def get(name: String): IO[Option[String]] = IO.pure(vars.get(name))
      override def entries: IO[scala.collection.immutable.Iterable[(String, String)]] = IO.pure(vars)
    }
}
