package genomebrowser.domain.catalog

/** The public slug of an annotation set, unique within its assembly. */
final case class AnnotationSetId private (value: String) extends AnyVal

object AnnotationSetId {
  val Pattern = "^[a-z0-9][a-z0-9._-]{0,63}$"
  val Reserved = "sequence"
  private val PatternRegex = Pattern.r

  def from(s: String): Either[CatalogError, AnnotationSetId] =
    if (PatternRegex.matches(s) && s != Reserved) Right(new AnnotationSetId(s))
    else Left(CatalogError.InvalidAnnotationSetId(s))
}
