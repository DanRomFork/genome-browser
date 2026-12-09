package genomebrowser.domain.annotation

import genomebrowser.domain.catalog.SequenceName
import genomebrowser.domain.{DisplayCoordinates, Span}

import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction, StandardCharsets}
import scala.annotation.tailrec

object Gff3 {

  final case class Row(
      sequence: SequenceName,
      featureType: String,
      span: Span,
      strand: Strand,
      attributes: Map[String, String]
  )

  /** `Right(None)` for blank, comment and directive lines. Columns 4 and 5 are converted to 0-based half-open. */
  def parseLine(line: String): Either[String, Option[Row]] =
    if (line.isBlank || line.startsWith("#")) Right(None)
    else {
      val cols = line.split("\t", -1)
      if (cols.length != 9) Left(s"expected 9 tab-separated columns, got ${cols.length}")
      else
        for {
          sequence <- SequenceName.from(cols(0)).left.map(_.message)
          first <- long(cols(3), "start")
          last <- long(cols(4), "end")
          span <- DisplayCoordinates.fromOneBased(first, last).left.map(_.message)
          strand <- Strand.fromGff(cols(6)).toRight(s"unknown strand '${cols(6)}'")
          attrs <- attributes(cols(8))
        } yield Some(Row(sequence, cols(2), span, strand, attrs))
    }

  /** Column 9 as a map, percent-decoded (not form decoding: `+` stays `+`). Multi-value attributes stay comma-joined.
    */
  def attributes(column9: String): Either[String, Map[String, String]] =
    if (column9 == "." || column9.isEmpty) Right(Map.empty)
    else
      column9.split(';').iterator.filter(_.nonEmpty).foldLeft[Either[String, Map[String, String]]](Right(Map.empty)) {
        (acc, pair) =>
          for {
            map <- acc
            eq = pair.indexOf('=')
            _ <- Either.cond(eq > 0, (), s"attribute '$pair' is not key=value")
            key <- decode(pair.substring(0, eq))
            value <- decode(pair.substring(eq + 1))
          } yield map.updated(key, value)
      }

  private def long(s: String, field: String): Either[String, Long] =
    s.toLongOption.toRight(s"$field '$s' is not an integer")

  private def decode(s: String): Either[String, String] =
    if (s.indexOf('%') < 0) Right(s)
    else
      bytes(s, 0, Vector.empty).flatMap { bs =>
        try
          Right(
            StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bs))
              .toString
          )
        catch { case _: CharacterCodingException => Left(s"percent escapes in '$s' are not valid UTF-8") }
      }

  @tailrec
  private def bytes(s: String, from: Int, acc: Vector[Array[Byte]]): Either[String, Array[Byte]] =
    if (from >= s.length) Right(acc.flatten.toArray)
    else if (s.charAt(from) == '%') {
      val hi = if (from + 2 < s.length) Character.digit(s.charAt(from + 1), 16) else -1
      val lo = if (from + 2 < s.length) Character.digit(s.charAt(from + 2), 16) else -1
      if (hi < 0 || lo < 0) Left(s"invalid percent escape in '$s'")
      else bytes(s, from + 3, acc :+ Array((hi * 16 + lo).toByte))
    } else {
      val next = s.indexOf('%', from) match {
        case -1 => s.length
        case at => at
      }
      bytes(s, next, acc :+ s.substring(from, next).getBytes(StandardCharsets.UTF_8))
    }
}
