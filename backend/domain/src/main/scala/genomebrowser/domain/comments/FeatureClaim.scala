package genomebrowser.domain.comments

import genomebrowser.domain.catalog.AnnotationSetId

/** What a client says a thread is on: a feature of an annotation set, and which part of it. Not yet checked. */
final case class FeatureClaim private (annotationSet: AnnotationSetId, featureId: String, part: FeaturePart)

object FeatureClaim {
  private val FeatureIdPattern = "^[!-~]{1,255}$".r

  /** Validates every field and reports all failures. */
  def from(set: String, featureId: String, part: String): Either[List[CommentError], FeatureClaim] = {
    val s = AnnotationSetId
      .from(set)
      .left
      .map(_ =>
        CommentError.InvalidFeatureContext(
          "annotation_set_id",
          s"must match ${AnnotationSetId.Pattern} and not be '${AnnotationSetId.Reserved}'"
        )
      )
    val id = Either.cond(
      FeatureIdPattern.matches(featureId),
      featureId,
      CommentError.InvalidFeatureContext("feature_id", "must be 1 to 255 printable ASCII characters without spaces")
    )
    val p = FeaturePart
      .from(part)
      .toRight(
        CommentError.InvalidFeatureContext("part", s"must be one of ${FeaturePart.all.map(_.value).mkString(", ")}")
      )
    (s, id, p) match {
      case (Right(a), Right(b), Right(c)) => Right(new FeatureClaim(a, b, c))
      case _                              => Left(List(s, id, p).collect { case Left(error) => error })
    }
  }
}
