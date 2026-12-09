package genomebrowser.domain.annotation

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.SequenceName

import java.util.zip.GZIPInputStream
import scala.io.Source
import scala.util.Using

/** Shared helpers for the annotation and feature-resolution suites. */
object AnnotationTestSupport {

  def span(start: Long, end: Long): Span =
    Span.from(start, end).fold(e => throw new AssertionError(s"bad span: ${e.message}"), identity)

  def seq(name: String): SequenceName =
    SequenceName.from(name).fold(e => throw new AssertionError(e.message), identity)

  /** A data line. `first` and `last` are 1-based inclusive, as in the file. */
  def gff(
      sequence: String,
      featureType: String,
      first: Long,
      last: Long,
      strand: String,
      attributes: String
  ): String =
    List(sequence, "test", featureType, first.toString, last.toString, ".", strand, ".", attributes).mkString("\t")

  /** A line for a 0-based half-open span. */
  def gffFor(sequence: String, featureType: String, sp: Span, strand: String, attributes: String): String =
    gff(sequence, featureType, sp.start + 1, sp.end, strand, attributes)

  def build(lines: String*): AnnotationIndex =
    AnnotationIndex.build(lines).fold(e => throw new AssertionError(s"build failed: $e"), identity)

  /** A top-level gene, one mRNA under it and the exons, in the given line order. */
  def transcriptLines(
      sequence: String,
      strand: String,
      exons: Seq[Span],
      geneId: String = "gene-G",
      geneName: String = "G",
      mrnaId: String = "rna-T",
      mrnaName: String = "T"
  ): List[String] = {
    val all = exons.map(_.start).min -> exons.map(_.end).max
    val host = span(all._1, all._2)
    gffFor(sequence, "gene", host, strand, s"ID=$geneId;Name=$geneName;gene=$geneName") ::
      gffFor(
        sequence,
        "mRNA",
        host,
        strand,
        s"ID=$mrnaId;Parent=$geneId;Name=$mrnaName;gene=$geneName;transcript_id=$mrnaName"
      ) ::
      exons.zipWithIndex.map { case (e, i) =>
        gffFor(sequence, "exon", e, strand, s"ID=exon-$mrnaId-$i;Parent=$mrnaId")
      }.toList
  }

  def tinyLines: List[String] =
    Using.resource(new GZIPInputStream(getClass.getResourceAsStream("/GCF_000000001.1_spike_genomic.gff.gz"))) { in =>
      Using.resource(Source.fromInputStream(in, "UTF-8"))(_.getLines().toList)
    }

  lazy val tinyIndex: AnnotationIndex = AnnotationIndex
    .build(tinyLines)
    .fold(e => throw new AssertionError(s"tiny fixture: $e"), identity)
}
