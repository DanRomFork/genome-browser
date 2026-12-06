package genomebrowser.db.comments

import genomebrowser.domain.comments.ThreadDetail

sealed trait CreateThreadResult
object CreateThreadResult {
  final case class Created(thread: ThreadDetail) extends CreateThreadResult
  final case class Replayed(thread: ThreadDetail) extends CreateThreadResult
  case object NotSignedIn extends CreateThreadResult
  final case class Invalid(message: String) extends CreateThreadResult
  case object Conflict extends CreateThreadResult
  case object Gone extends CreateThreadResult
}

sealed trait ThreadLookup
object ThreadLookup {
  final case class Found(thread: ThreadDetail) extends ThreadLookup
  case object NotFound extends ThreadLookup
  case object Gone extends ThreadLookup
}
