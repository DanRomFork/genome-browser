package genomebrowser.domain.comments

sealed abstract class ThreadStatus(val dbValue: String)

object ThreadStatus {
  case object Visible extends ThreadStatus("visible")
  case object Hidden extends ThreadStatus("hidden")
  case object Deleted extends ThreadStatus("deleted")

  val all: List[ThreadStatus] = List(Visible, Hidden, Deleted)

  def fromDb(s: String): Option[ThreadStatus] = all.find(_.dbValue == s)

  /** A thread is visible while any comment is, hidden while only hidden ones remain, else deleted. */
  def of(visible: Int, hidden: Int): ThreadStatus =
    if (visible > 0) Visible else if (hidden > 0) Hidden else Deleted
}
