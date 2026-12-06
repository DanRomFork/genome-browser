package genomebrowser.domain.comments

sealed abstract class CommentStatus(val dbValue: String)

object CommentStatus {
  case object Visible extends CommentStatus("visible")
  case object Hidden extends CommentStatus("hidden")
  case object Deleted extends CommentStatus("deleted")

  val all: List[CommentStatus] = List(Visible, Hidden, Deleted)

  def fromDb(s: String): Option[CommentStatus] = all.find(_.dbValue == s)
}
