package genomebrowser.domain.comments

import genomebrowser.domain.Span
import genomebrowser.domain.annotation.{AnnotationIndex, ExonHost}
import genomebrowser.domain.catalog.SequenceName

object FeatureResolution {
  import FeatureMismatch.*

  /** Checks the claim against the index and the thread's sequence and span, and computes the label. */
  def resolve(
      index: AnnotationIndex,
      claim: FeatureClaim,
      sequence: SequenceName,
      span: Span
  ): Either[FeatureMismatch, FeatureContext] = {
    val id = claim.featureId
    val label = claim.part match {
      case FeaturePart.Gene =>
        index.gene(id) match {
          case Some(g) =>
            for {
              _ <- onSequence(id, g.sequence, sequence)
              _ <- Either.cond(g.span == span, (), SpanMismatch("Gene", id, g.span, span))
            } yield FeatureLabel.gene(g)
          case None =>
            Left(if (index.host(id).isDefined) NotAGene(id) else UnknownFeature(id, claim.annotationSet))
        }
      case part =>
        index.host(id) match {
          case None =>
            Left(if (index.gene(id).isDefined) NotATranscript(id) else UnknownFeature(id, claim.annotationSet))
          case Some(h) => resolveHost(h, part, sequence, span)
        }
    }
    label.map(FeatureContext.resolved(claim, _))
  }

  private def resolveHost(
      h: ExonHost,
      part: FeaturePart,
      sequence: SequenceName,
      span: Span
  ): Either[FeatureMismatch, String] =
    for {
      _ <- onSequence(h.id, h.sequence, sequence)
      label <- part match {
        case FeaturePart.Transcript if h.parent.isEmpty => Left(TopLevelHost(h.id))
        case FeaturePart.Transcript                     =>
          Either.cond(h.span == span, FeatureLabel.transcript(h), SpanMismatch("Transcript", h.id, h.span, span))
        case FeaturePart.Exon =>
          for {
            _ <- Either.cond(h.numbered, (), NoStrand(h.id))
            n <- h.exonNumber(span).toRight(NoSuchExon(h.id, span))
          } yield FeatureLabel.exon(n, h)
        case FeaturePart.Intron =>
          for {
            _ <- Either.cond(h.numbered, (), NoStrand(h.id))
            n <- h.intronNumber(span).toRight(NoSuchIntron(h.id, span))
          } yield FeatureLabel.intron(n, h)
        case FeaturePart.Gene => Left(NotAGene(h.id))
      }
    } yield label

  private def onSequence(id: String, actual: SequenceName, requested: SequenceName): Either[FeatureMismatch, Unit] =
    Either.cond(actual == requested, (), OtherSequence(id, actual, requested))
}
