package genomebrowser.cli.register

import cats.data.Validated
import cats.syntax.all.*
import genomebrowser.domain.catalog.*

/** Pure parsers for the files import.sh writes; every problem is returned as a message. */
object ImportFiles {
  val AssemblyKeys: List[String] =
    List("accession", "assembly_name", "organism", "taxon_id", "source", "fasta_md5")
  val ManifestKeys: List[String] =
    List("accession", "annotation_set", "annotation_source", "annotation_release", "gff_md5")

  private type V[A] = Validated[List[String], A]

  private val MaxEcho = 200

  private[register] def clip(s: String): String = if (s.length <= MaxEcho) s else s.take(MaxEcho) + "…"

  private def lines(text: String): List[String] = text.linesIterator.filter(_.nonEmpty).toList

  /** `key<TAB>value` lines; `format` must be 1 and every key in `required` must be present. */
  def parseKeyValues(text: String, required: List[String]): Either[List[String], Map[String, String]] = {
    val parsed = lines(text).map { line =>
      line.split("\t", 2) match {
        case Array(k, v) if k.nonEmpty => Right(k -> v)
        case _                         => Left(s"malformed line '${clip(line)}', expected key<TAB>value")
      }
    }
    val malformed = parsed.collect { case Left(e) => e }
    val pairs = parsed.collect { case Right(kv) => kv }
    val duplicates =
      pairs.groupBy(_._1).collect { case (k, kvs) if kvs.size > 1 => s"duplicate key '$k'" }.toList.sorted
    val map = pairs.toMap
    val missing = ("format" :: required).filterNot(map.contains).map(k => s"missing key '$k'")
    val badFormat = map.get("format").filter(_ != "1").map(f => s"unsupported format '$f', expected 1").toList
    val problems = malformed ++ duplicates ++ missing ++ badFormat
    if (problems.isEmpty) Right(map) else Left(problems)
  }

  /** (name, length) per fai line, in file order. */
  def parseFai(text: String): Either[List[String], List[(String, Long)]] = {
    val parsed = lines(text).map { line =>
      line.split("\t", -1) match {
        case Array(name, len, _, _, _) =>
          len.toLongOption.filter(_ > 0) match {
            case Some(l) if name.nonEmpty => Right(name -> l)
            case _                        => Left(s"bad name or length in line '${clip(line)}'")
          }
        case cols => Left(s"expected 5 tab-separated columns, got ${cols.length} in line '${clip(line)}'")
      }
    }
    val problems = parsed.collect { case Left(e) => e }
    if (problems.nonEmpty) Left(problems)
    else if (parsed.isEmpty) Left(List("no sequences"))
    else Right(parsed.collect { case Right(x) => x })
  }

  /** Aliases per sequence in fai order; the file must list exactly the fai names, in fai order. */
  def parseAliases(text: String, faiNames: List[String]): Either[List[String], List[List[String]]] = {
    val rows = lines(text).map(_.split("\t", -1).toList)
    val names = rows.map(_.head)
    if (names == faiNames) Right(rows.map(_.tail.filter(_.nonEmpty)))
    else {
      val missing = faiNames.filterNot(names.contains).map(n => s"missing sequence '${clip(n)}'")
      val extra = names.filterNot(faiNames.contains).map(n => s"unknown sequence '${clip(n)}'")
      val problems = missing ++ extra
      Left(if (problems.nonEmpty) problems else List("sequences are not in the same order as the fai"))
    }
  }

  private def check[A](e: Either[CatalogError, A]): V[A] = Validated.fromEither(e.left.map(x => List(clip(x.message))))

  def toRegistration(
      assembly: Map[String, String],
      manifest: Map[String, String],
      fai: List[(String, Long)],
      aliases: List[List[String]]
  ): Either[List[String], AssemblyRegistration] = {
    val sequences: V[List[RefSequence]] =
      fai.zip(aliases).traverse { case ((name, length), as) =>
        (check(SequenceName.from(name)), as.traverse(a => check(SequenceName.from(a)))).mapN(RefSequence(_, length, _))
      }
    val organism: V[Organism] = (
      Validated.valid[List[String], String](assembly("organism")),
      assembly("taxon_id").toIntOption
        .toRight(List(s"taxon_id '${clip(assembly("taxon_id"))}' is not an integer"))
        .toValidated
        .andThen(i => check(TaxonId.from(i)))
    ).mapN(Organism(_, _))
    val set: V[NewAnnotationSet] =
      check(AnnotationSetId.from(manifest("annotation_set"))).map(
        NewAnnotationSet(_, manifest("annotation_source"), manifest("annotation_release"))
      )

    (check(Accession.from(assembly("accession"))), organism, sequences, set).tupled.toEither.flatMap {
      case (accession, org, seqs, annotationSet) =>
        AssemblyRegistration
          .from(accession, assembly("assembly_name"), assembly("source"), org, seqs, annotationSet)
          .leftMap(_.map(_.message))
    }
  }
}
