package genomebrowser.domain.comments

import genomebrowser.domain.catalog.CatalogError

sealed trait CommentError {
  def message: String
}

object CommentError {
  case object BlankBody extends CommentError {
    def message: String = "body must contain at least one non-whitespace character"
  }

  case object BodyTooLong extends CommentError {
    def message: String = s"body must have at most ${CommentPolicy.BodyMax} characters"
  }

  case object BodyControlCharacter extends CommentError {
    def message: String =
      "body must not contain control characters other than tab and line breaks, or unpaired surrogates"
  }

  final case class InvalidAccession(error: CatalogError) extends CommentError {
    def message: String = error.message
  }

  final case class InvalidSequenceName(error: CatalogError) extends CommentError {
    def message: String = error.message
  }

  final case class InvalidFeatureContext(field: String, rule: String) extends CommentError {
    def message: String = s"feature_context.$field $rule"
  }

  case object InvertedRegion extends CommentError {
    def message: String = "start must not be greater than end"
  }

  case object InvalidRevision extends CommentError {
    def message: String = "expected_revision must be at least 1"
  }
}
