package genomebrowser.domain.comments

import genomebrowser.domain.accounts.DisplayName

sealed trait Author

object Author {
  val DeletedUserLabel: String = "deleted user"

  final case class Named(name: DisplayName) extends Author
  case object DeletedUser extends Author
}
