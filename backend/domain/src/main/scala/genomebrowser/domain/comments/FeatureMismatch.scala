package genomebrowser.domain.comments

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.{AnnotationSetId, SequenceName}

sealed trait FeatureMismatch {
  def message: String
}

object FeatureMismatch {
  private def coords(span: Span): String = s"start=${span.start} end=${span.end}"

  final case class UnknownFeature(featureId: String, set: AnnotationSetId) extends FeatureMismatch {
    def message: String = s"No feature $featureId in annotation set ${set.value}"
  }

  final case class NotAGene(featureId: String) extends FeatureMismatch {
    def message: String = s"Feature $featureId is not a top-level feature, so it is not a gene"
  }

  final case class NotATranscript(featureId: String) extends FeatureMismatch {
    def message: String = s"Feature $featureId has no exons, so it is not a transcript"
  }

  final case class TopLevelHost(featureId: String) extends FeatureMismatch {
    def message: String = s"Feature $featureId is a top-level feature; use part gene"
  }

  final case class OtherSequence(featureId: String, actual: SequenceName, requested: SequenceName)
      extends FeatureMismatch {
    def message: String = s"Feature $featureId is on ${actual.value}, not ${requested.value}"
  }

  /** `kind` is `Gene` or `Transcript`. */
  final case class SpanMismatch(kind: String, featureId: String, actual: Span, requested: Span)
      extends FeatureMismatch {
    def message: String = s"$kind $featureId spans ${coords(actual)}, not ${coords(requested)}"
  }

  final case class NoSuchExon(featureId: String, requested: Span) extends FeatureMismatch {
    def message: String = s"No exon of $featureId has ${coords(requested)}"
  }

  final case class NoSuchIntron(featureId: String, requested: Span) extends FeatureMismatch {
    def message: String = s"$featureId has no intron with ${coords(requested)}"
  }

  final case class NoStrand(featureId: String) extends FeatureMismatch {
    def message: String = s"$featureId has no strand, so its exons are not numbered"
  }
}
