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

/** `body` and `author` are Some exactly when the status is Visible, and `mine` is false otherwise. */
final case class CommentView(
    id: CommentId,
    status: CommentStatus,
    body: Option[CommentBody],
    author: Option[Author],
    createdAt: Instant,
    mine: Boolean
)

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
