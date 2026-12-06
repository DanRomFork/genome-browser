package genomebrowser.domain.comments

import genomebrowser.domain.catalog.AnnotationSetId

/** The annotation feature a thread was started on. */
final case class FeatureContext private (
    annotationSet: AnnotationSetId,
    featureId: String,
    featureType: String,
    label: String
)

object FeatureContext {
  private val FeatureIdPattern = "^[!-~]{1,255}$".r
  private val FeatureTypePattern = "^[!-~]{1,64}$".r

  /** Validates every field and reports all failures. The label is stripped. */
  def from(
      annotationSetId: String,
      featureId: String,
      featureType: String,
      label: String
  ): Either[List[CommentError], FeatureContext] = {
    val set = AnnotationSetId
      .from(annotationSetId)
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
    val tpe = Either.cond(
      FeatureTypePattern.matches(featureType),
      featureType,
      CommentError.InvalidFeatureContext("feature_type", "must be 1 to 64 printable ASCII characters without spaces")
    )
    val stripped = label.strip()
    val length = stripped.codePointCount(0, stripped.length)
    val lbl: Either[CommentError, String] =
      if (length < 1 || length > CommentPolicy.FeatureLabelMax)
        Left(CommentError.InvalidFeatureContext("label", s"must be 1 to ${CommentPolicy.FeatureLabelMax} characters"))
      else if (stripped.codePoints().anyMatch(isForbidden))
        Left(CommentError.InvalidFeatureContext("label", "must not contain control or line separator characters"))
      else Right(stripped)
    (set, id, tpe, lbl) match {
      case (Right(s), Right(i), Right(t), Right(l)) => Right(new FeatureContext(s, i, t, l))
      case _ => Left(List(set, id, tpe, lbl).collect { case Left(error) => error })
    }
  }

  private def isForbidden(cp: Int): Boolean = {
    val t = Character.getType(cp)
    t == Character.CONTROL.toInt || t == Character.LINE_SEPARATOR.toInt || t == Character.PARAGRAPH_SEPARATOR.toInt
  }
}
