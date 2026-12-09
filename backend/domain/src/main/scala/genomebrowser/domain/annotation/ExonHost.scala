package genomebrowser.domain.annotation

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.SequenceName

/** A feature with at least one `exon` child: a transcript, or a top-level pseudogene or tRNA with exons under it. */
final case class ExonHost(
    id: String,
    featureType: String,
    sequence: SequenceName,
    strand: Strand,
    span: Span,
    name: String,
    parent: Option[String],
    gene: Option[GeneFeature],
    exons: Vector[Span],
    product: Option[String],
    partial: Boolean
) {

  def numbered: Boolean = strand != Strand.Unstranded

  /** 1-based, from the 5′ end. */
  def exon(n: Int): Option[Span] = if (numbered) exons.lift(n - 1) else None

  /** The gap between exon `n` and `n + 1`; `None` when they touch, `n` is out of range or the host is unnumbered. */
  def intron(n: Int): Option[Span] =
    if (!numbered || n < 1 || n >= exons.size) None
    else {
      val (a, b) = (exons(n - 1), exons(n))
      val gap = if (strand == Strand.Plus) Span.from(a.end, b.start) else Span.from(b.end, a.start)
      gap.toOption
    }

  def exonNumber(span: Span): Option[Int] =
    if (numbered) Some(exons.indexOf(span) + 1).filter(_ > 0) else None

  def intronNumber(span: Span): Option[Int] =
    (1 until exons.size).find(n => intron(n).contains(span))
}
