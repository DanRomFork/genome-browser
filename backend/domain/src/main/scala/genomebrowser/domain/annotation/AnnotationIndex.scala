package genomebrowser.domain.annotation

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.SequenceName

import scala.annotation.tailrec
import scala.collection.mutable

final class AnnotationIndex private (genesById: Map[String, GeneFeature], hostsById: Map[String, ExonHost]) {

  /** Top-level features. */
  def gene(id: String): Option[GeneFeature] = genesById.get(id)

  def host(id: String): Option[ExonHost] = hostsById.get(id)

  def hosts: Iterable[ExonHost] = hostsById.values

  def geneCount: Int = genesById.size

  def hostCount: Int = hostsById.size
}

object AnnotationIndex {

  private val Skipped = Set("CDS", "cDNA_match", "match", "match_part", "region")
  private val MaxDepth = 32

  private final case class Rec(
      id: String,
      featureType: String,
      sequence: SequenceName,
      span: Span,
      strand: Strand,
      parent: Option[String],
      geneName: String,
      transcriptName: String,
      geneDbId: Option[String],
      product: Option[String],
      partial: Boolean
  ) {
    def gene: GeneFeature = GeneFeature(id, featureType, sequence, span, strand, geneName, geneDbId)
  }

  /** One pass over the lines (blank, comment and directive lines included). Skips CDS, cDNA_match, match, match_part
    * and region rows. Exons are grouped under each `Parent` (comma-split), whatever the row order. A non-exon `ID` seen
    * on more than one row (a multi-line feature) is dropped. Stops at `##FASTA`. Returns the first malformed data line
    * as a `Left`.
    */
  def build(lines: IterableOnce[String]): Either[GffError, AnnotationIndex] = {
    val recs = mutable.HashMap.empty[String, Rec]
    val duplicates = mutable.HashSet.empty[String]
    val exons = mutable.HashMap.empty[String, mutable.ArrayBuffer[Span]]

    def accept(row: Gff3.Row): Unit =
      if (Skipped.contains(row.featureType)) ()
      else if (row.featureType == "exon")
        parents(row).foreach(p => exons.getOrElseUpdate(p, mutable.ArrayBuffer.empty) += row.span)
      else
        row.attributes.get("ID").foreach { id =>
          if (recs.contains(id)) duplicates += id else recs.update(id, rec(id, row))
        }

    @tailrec
    def scan(it: Iterator[String], lineNo: Long): Option[GffError] =
      if (!it.hasNext) None
      else {
        val line = it.next()
        if (line.startsWith("##FASTA")) None
        else
          Gff3.parseLine(line) match {
            case Left(message) => Some(GffError(lineNo, message))
            case Right(row)    =>
              row.foreach(accept)
              scan(it, lineNo + 1)
          }
      }

    val error = scan(lines.iterator, 1L)
    error.toLeft(()).map { _ =>
      duplicates.foreach(recs.remove)
      val genes = recs.valuesIterator.filter(_.parent.isEmpty).map(r => r.id -> r.gene).toMap
      val hosts = recs.valuesIterator.flatMap { r =>
        exons.get(r.id).map(spans => r.id -> host(r, spans.distinct.toVector, recs, genes))
      }.toMap
      new AnnotationIndex(genes, hosts)
    }
  }

  // Known limitation: Parent is split on commas after percent-decoding, so an ID containing %2C is split.
  // NCBI IDs never contain commas.
  private def parents(row: Gff3.Row): List[String] =
    row.attributes.get("Parent").toList.flatMap(_.split(',').toList).filter(_.nonEmpty)

  private def rec(id: String, row: Gff3.Row): Rec = {
    val a = row.attributes
    val name = a.get("Name")
    Rec(
      id = id,
      featureType = row.featureType,
      sequence = row.sequence,
      span = row.span,
      strand = row.strand,
      parent = parents(row).headOption,
      geneName = a.get("gene").orElse(name).getOrElse(id),
      transcriptName = a.get("transcript_id").orElse(name).getOrElse(id),
      geneDbId = a.get("Dbxref").flatMap(_.split(',').collectFirst { case d if d.startsWith("GeneID:") => d.drop(7) }),
      product = a.get("product"),
      partial = a.get("partial").contains("true")
    )
  }

  private def host(
      r: Rec,
      spans: Vector[Span],
      recs: collection.Map[String, Rec],
      genes: Map[String, GeneFeature]
  ): ExonHost =
    ExonHost(
      id = r.id,
      featureType = r.featureType,
      sequence = r.sequence,
      strand = r.strand,
      span = r.span,
      name = r.transcriptName,
      parent = r.parent,
      gene = topLevel(r, recs, 0).flatMap(t => genes.get(t.id)),
      exons = ExonNumbering.fivePrimeOrder(spans, r.strand).getOrElse(spans.sortBy(_.start)),
      product = r.product,
      partial = r.partial
    )

  private def topLevel(r: Rec, recs: collection.Map[String, Rec], depth: Int): Option[Rec] =
    r.parent match {
      case None                         => Some(r)
      case Some(_) if depth >= MaxDepth => None
      case Some(p)                      => recs.get(p).flatMap(topLevel(_, recs, depth + 1))
    }
}
