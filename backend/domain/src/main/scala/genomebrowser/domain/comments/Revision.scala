package genomebrowser.domain.comments

/** A comment's version number: 1 until the first edit. */
final case class Revision private (value: Int) extends AnyVal {
  def next: Revision = new Revision(value + 1)
}

object Revision {
  val First: Revision = new Revision(1)

  def from(n: Int): Either[CommentError, Revision] =
    if (n >= 1) Right(new Revision(n)) else Left(CommentError.InvalidRevision)
}
