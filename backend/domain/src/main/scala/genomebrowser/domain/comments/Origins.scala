package genomebrowser.domain.comments

import genomebrowser.domain.Span
import genomebrowser.domain.accounts.UserId
import genomebrowser.domain.catalog.{Accession, SequenceName}

/** What an idempotent thread create is compared on: the same id with the same origin is a replay. */
final case class ThreadOrigin(
    author: UserId,
    assembly: Accession,
    sequence: SequenceName,
    span: Span,
    body: CommentBody,
    featureContext: Option[FeatureContext]
)

final case class CommentOrigin(thread: ThreadId, author: UserId, body: CommentBody)
