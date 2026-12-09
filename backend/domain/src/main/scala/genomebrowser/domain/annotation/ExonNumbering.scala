package genomebrowser.domain.annotation

import genomebrowser.domain.Span

object ExonNumbering {

  /** 5′ to 3′: ascending start on `Plus`, descending on `Minus`; `None` when `Unstranded`. */
  def fivePrimeOrder(exons: Seq[Span], strand: Strand): Option[Vector[Span]] = strand match {
    case Strand.Plus       => Some(exons.sortBy(_.start).toVector)
    case Strand.Minus      => Some(exons.sortBy(s => -s.start).toVector)
    case Strand.Unstranded => None
  }
}
