package genomebrowser.domain.comments

/** `expected` is the revision the editor saw. */
final case class CommentEdit private (body: CommentBody, expected: Revision)

object CommentEdit {

  /** Validates both fields and reports all failures. */
  def from(body: String, expectedRevision: Int): Either[List[CommentError], CommentEdit] = {
    val text = CommentBody.from(body)
    val revision = Revision.from(expectedRevision)
    (text, revision) match {
      case (Right(b), Right(r)) => Right(new CommentEdit(b, r))
      case _                    => Left(text.left.toOption.toList ++ revision.left.toOption.toList)
    }
  }
}
