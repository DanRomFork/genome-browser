package genomebrowser.domain.comments

/** The annotation feature a thread was started on, with the label the server computed for it. */
final case class FeatureContext private (claim: FeatureClaim, label: String)

object FeatureContext {

  /** Stored rows: validates every field and reports all failures. The label is stripped. */
  def from(
      annotationSetId: String,
      featureId: String,
      part: String,
      label: String
  ): Either[List[CommentError], FeatureContext] = {
    val claim = FeatureClaim.from(annotationSetId, featureId, part)
    val stripped = label.strip()
    val length = stripped.codePointCount(0, stripped.length)
    val lbl: Either[CommentError, String] =
      if (length < 1 || length > CommentPolicy.FeatureLabelMax)
        Left(CommentError.InvalidFeatureContext("label", s"must be 1 to ${CommentPolicy.FeatureLabelMax} characters"))
      else if (stripped.codePoints().anyMatch(isForbidden))
        Left(CommentError.InvalidFeatureContext("label", "must not contain control or line separator characters"))
      else Right(stripped)
    (claim, lbl) match {
      case (Right(c), Right(l)) => Right(new FeatureContext(c, l))
      case _                    => Left(claim.left.getOrElse(Nil) ++ lbl.left.toOption.toList)
    }
  }

  private[comments] def resolved(claim: FeatureClaim, label: String): FeatureContext =
    new FeatureContext(claim, label)

  private def isForbidden(cp: Int): Boolean = {
    val t = Character.getType(cp)
    t == Character.CONTROL.toInt || t == Character.LINE_SEPARATOR.toInt || t == Character.PARAGRAPH_SEPARATOR.toInt
  }
}
