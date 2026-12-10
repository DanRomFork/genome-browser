package genomebrowser.cli.demo

import genomebrowser.domain.Span
import genomebrowser.domain.annotation.{ExonHost, Strand}
import genomebrowser.domain.catalog.AnnotationSetId

/** What part of the picked transcript a demo thread covers. */
sealed trait Target

object Target {
  case object Gene extends Target
  case object Transcript extends Target
  final case class Exon(n: Int) extends Target
  final case class Intron(n: Int) extends Target

  /** The middle base of exon `exon`. */
  final case class Base(exon: Int) extends Target

  /** Upstream of the transcript's 5′ end: `gap` bases away, `length` bases long, clamped to the sequence. */
  final case class Upstream(gap: Long, length: Long) extends Target

  /** The thread's span, or `None` when the target does not exist on this transcript or leaves the sequence. */
  def span(t: Target, host: ExonHost, sequenceLength: Long): Option[Span] = {
    val found = t match {
      case Gene => geneRef(host).map(_._2)
      // A top-level host (no gene parent) has no transcript claim the server accepts; skip it.
      case Transcript => Option.when(host.parent.nonEmpty)(host.span)
      case Exon(n)    => host.exon(n)
      case Intron(n)  => host.intron(n)
      case Base(n) => host.exon(n).flatMap(e => Span.from(e.start + e.length / 2, e.start + e.length / 2 + 1).toOption)
      case Upstream(g, l) => upstream(host, g, l, sequenceLength)
    }
    found.filter(_.fitsWithin(sequenceLength))
  }

  /** The feature claim `(annotation set, feature id, part)` to send, or `None` for targets without a feature context.
    */
  def claim(t: Target, host: ExonHost, set: AnnotationSetId): Option[(String, String, String)] = t match {
    case Gene       => geneRef(host).map { case (id, _) => (set.value, id, "gene") }
    case Transcript => Some((set.value, host.id, "transcript"))
    case Exon(_)    => Some((set.value, host.id, "exon"))
    case Intron(_)  => Some((set.value, host.id, "intron"))
    case _          => None
  }

  /** The exon number a body can refer to as `{exon}`. */
  def exonNumber(t: Target): Option[Int] = t match {
    case Exon(n)   => Some(n)
    case Intron(n) => Some(n)
    case Base(n)   => Some(n)
    case _         => None
  }

  private def geneRef(host: ExonHost): Option[(String, Span)] =
    host.gene.map(g => (g.id, g.span)).orElse(Option.when(host.parent.isEmpty)((host.id, host.span)))

  private def upstream(host: ExonHost, gap: Long, length: Long, sequenceLength: Long): Option[Span] =
    host.strand match {
      case Strand.Plus  => Span.from(math.max(0L, host.span.start - gap - length), host.span.start - gap).toOption
      case Strand.Minus =>
        Span.from(host.span.end + gap, math.min(sequenceLength, host.span.end + gap + length)).toOption
      case Strand.Unstranded => None
    }
}
