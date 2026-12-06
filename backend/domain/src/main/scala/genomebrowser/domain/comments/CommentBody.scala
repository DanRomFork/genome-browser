package genomebrowser.domain.comments

/** A comment body, kept exactly as typed: no trimming and no normalisation. */
final case class CommentBody private (value: String) extends AnyVal

object CommentBody {

  def from(raw: String): Either[CommentError, CommentBody] =
    if (raw.codePointCount(0, raw.length) > CommentPolicy.BodyMax) Left(CommentError.BodyTooLong)
    else if (raw.codePoints().anyMatch(isForbidden)) Left(CommentError.BodyControlCharacter)
    else if (raw.strip().isEmpty) Left(CommentError.BlankBody)
    else Right(new CommentBody(raw))

  private def isForbidden(cp: Int): Boolean =
    (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) ||
      (Character.getType(cp) == Character.CONTROL.toInt && cp != '\t' && cp != '\n' && cp != '\r')
}
