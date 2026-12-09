package genomebrowser.db.comments

import genomebrowser.domain.catalog.AnnotationSetId
import genomebrowser.domain.comments.{
  CommentRevision,
  CommentView,
  MarkerBin,
  ThreadCursor,
  ThreadDetail,
  ThreadStatus,
  ThreadSummary
}

sealed trait CreateThreadResult
object CreateThreadResult {
  final case class Created(thread: ThreadDetail) extends CreateThreadResult
  final case class Replayed(thread: ThreadDetail) extends CreateThreadResult
  case object NotSignedIn extends CreateThreadResult
  final case class Invalid(message: String) extends CreateThreadResult
  case object Conflict extends CreateThreadResult
  case object Gone extends CreateThreadResult
  final case class RateLimited(retryAfterSeconds: Long) extends CreateThreadResult
  final case class AnnotationUnavailable(set: AnnotationSetId) extends CreateThreadResult
}

sealed trait ThreadLookup
object ThreadLookup {
  final case class Found(thread: ThreadDetail) extends ThreadLookup
  case object NotFound extends ThreadLookup
  case object Gone extends ThreadLookup
}

sealed trait RevisionsLookup
object RevisionsLookup {
  // Non-empty, oldest first; the last one is the current version.
  final case class Found(revisions: List[CommentRevision]) extends RevisionsLookup
  case object NotFound extends RevisionsLookup
  case object Gone extends RevisionsLookup
}

sealed trait ReplyResult
object ReplyResult {
  final case class Created(comment: CommentView) extends ReplyResult
  final case class Replayed(comment: CommentView) extends ReplyResult
  case object NotSignedIn extends ReplyResult
  case object ThreadNotFound extends ReplyResult
  case object Conflict extends ReplyResult
  case object ThreadGone extends ReplyResult
  // The id names a hidden or deleted comment in a visible thread; a removed thread is ThreadGone.
  case object CommentGone extends ReplyResult
  final case class RateLimited(retryAfterSeconds: Long) extends ReplyResult
}

sealed trait DeleteCommentResult
object DeleteCommentResult {
  case object Deleted extends DeleteCommentResult
  case object NotFound extends DeleteCommentResult
  case object NotAuthor extends DeleteCommentResult
  case object NotSignedIn extends DeleteCommentResult
}

sealed trait EditCommentResult
object EditCommentResult {
  final case class Edited(comment: CommentView) extends EditCommentResult
  final case class Unchanged(comment: CommentView) extends EditCommentResult
  case object NotSignedIn extends EditCommentResult
  case object NotFound extends EditCommentResult
  case object NotAuthor extends EditCommentResult
  case object Gone extends EditCommentResult
  case object Stale extends EditCommentResult
}

sealed trait MarkersResult
object MarkersResult {
  final case class Threads(threads: List[ThreadSummary]) extends MarkersResult
  final case class Bins(bins: List[MarkerBin]) extends MarkersResult
  case object UnknownAssembly extends MarkersResult
  case object UnknownSequence extends MarkersResult
}

final case class ThreadPage(threads: List[ThreadSummary], next: Option[ThreadCursor])

sealed trait HideCommentResult
object HideCommentResult {
  final case class Hidden(thread: ThreadStatus) extends HideCommentResult
  final case class AlreadyHidden(thread: ThreadStatus) extends HideCommentResult
  case object IsDeleted extends HideCommentResult
  case object NotFound extends HideCommentResult
}
