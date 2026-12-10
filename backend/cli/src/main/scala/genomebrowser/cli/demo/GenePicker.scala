package genomebrowser.cli.demo

import genomebrowser.domain.annotation.{AnnotationIndex, ExonHost, Strand}
import genomebrowser.domain.catalog.Assembly

import java.util.Locale

object GenePicker {

  /** Deterministic picks by scenario key, and the scenarios that were skipped with a reason.
    *
    * Candidates are mRNA rows on a catalog sequence with a strand, not partial. They are ordered by catalog sequence
    * order, then start, end and id. Each scenario takes the first eligible candidate whose gene is unused and whose
    * product starts with a preferred product (in order); else the first with an unused gene; else the first.
    */
  def pick(
      scenarios: List[Scenario],
      index: AnnotationIndex,
      assembly: Assembly
  ): (Map[String, ExonHost], List[(String, String)]) = {
    val sequences = assembly.sequences.zipWithIndex.map { case (s, i) => s.name -> (i, s.length) }.toMap
    val candidates = index.hosts.iterator
      .filter(h => h.featureType == "mRNA" && h.numbered && !h.partial && sequences.contains(h.sequence))
      .toList
      .sortBy(h => (sequences(h.sequence)._1, h.span.start, h.span.end, h.id))

    scenarios.foldLeft((Map.empty[String, ExonHost], List.empty[(String, String)], Set.empty[String])) {
      case ((picks, skipped, used), s) =>
        def feasible(h: ExonHost): Boolean = Target.span(s.target, h, sequences(h.sequence)._2).isDefined
        val chosen: Either[String, ExonHost] = s.query.sameGeneAs match {
          case Some(other) =>
            picks
              .get(other)
              .toRight(s"scenario $other was skipped")
              .filterOrElse(feasible, s"the target does not exist on the gene picked for $other")
          case None =>
            val eligible = candidates.filter { h =>
              s.query.strand.forall(_ == h.strand) && h.exons.size >= s.query.minExons && feasible(h)
            }
            val fresh = eligible.filterNot(h => used.contains(geneKey(h)))
            val byProduct = s.query.products.map(_.toLowerCase(Locale.ROOT)).iterator.flatMap { p =>
              fresh.find(_.product.exists(_.toLowerCase(Locale.ROOT).startsWith(p)))
            }
            byProduct
              .nextOption()
              .orElse(fresh.headOption)
              .orElse(eligible.headOption)
              .toRight(
                s"no mRNA on ${strandText(s.query)} with at least ${s.query.minExons} exons has the target"
              )
        }
        chosen match {
          case Right(h)  => (picks.updated(s.key, h), skipped, used + geneKey(h))
          case Left(why) => (picks, skipped :+ (s.key -> why), used)
        }
    } match { case (picks, skipped, _) => (picks, skipped) }
  }

  private def strandText(q: GeneQuery): String = q.strand match {
    case Some(Strand.Plus)  => "the plus strand"
    case Some(Strand.Minus) => "the minus strand"
    case _                  => "either strand"
  }

  private def geneKey(h: ExonHost): String = h.gene.map(_.id).getOrElse(h.id)
}
