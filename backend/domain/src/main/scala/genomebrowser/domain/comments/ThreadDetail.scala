package genomebrowser.domain.comments

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.{Accession, SequenceName}

import java.time.Instant

final case class ThreadDetail(
    id: ThreadId,
    assembly: Accession,
    sequence: SequenceName,
    span: Span,
    featureContext: Option[FeatureContext],
    commentCount: Int,
    createdAt: Instant,
    lastActivityAt: Instant,
    comments: List[CommentView]
)

/** `body`, `author` and `revision` are Some exactly when the status is Visible, and `mine` is false otherwise.
  * `editedAt` is Some exactly when the comment is Visible and its revision is above First.
  */
final case class CommentView(
    id: CommentId,
    status: CommentStatus,
    body: Option[CommentBody],
    author: Option[Author],
    revision: Option[Revision],
    editedAt: Option[Instant],
    createdAt: Instant,
    mine: Boolean
)

/** One version of a comment's text, as read from its history. */
final case class CommentRevision(revision: Revision, body: CommentBody, createdAt: Instant)

final case class ThreadSummary(
    id: ThreadId,
    sequence: SequenceName,
    span: Span,
    commentCount: Int,
    createdAt: Instant,
    lastActivityAt: Instant,
    preview: String,
    author: Author,
    featureLabel: Option[String]
)

final case class MarkerBin(span: Span, count: Int)
