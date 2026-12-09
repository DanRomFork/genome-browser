package genomebrowser.db.comments

import cats.syntax.all.*
import doobie.*
import genomebrowser.domain.Span
import genomebrowser.domain.accounts.{DisplayName, UserId}
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.*

// Turns stored rows into domain values. Stored values were validated on the way in, so a failure
// here means the database was edited by hand.
private[comments] object ThreadLoader {

  def stored[A](what: String, value: Either[Any, A]): A =
    value.fold(e => throw new IllegalStateException(s"corrupt $what: $e"), identity)

  def featureContext(
      set: Option[String],
      id: Option[String],
      part: Option[String],
      label: Option[String]
  ): Option[FeatureContext] =
    (set, id, part, label).mapN(FeatureContext.from(_, _, _, _)).map(stored("feature context", _))

  def claim(set: Option[String], id: Option[String], part: Option[String]): Option[FeatureClaim] =
    (set, id, part).mapN(FeatureClaim.from(_, _, _)).map(stored("feature claim", _))

  def origin(row: CommentSql.OriginRow): ThreadOrigin =
    ThreadOrigin(
      UserId(row.createdBy),
      stored("accession", Accession.from(row.accession)),
      stored("sequence name", SequenceName.from(row.sequence)),
      stored("span", Span.from(row.start, row.end)),
      stored("body", CommentBody.from(row.body)),
      claim(row.featureSet, row.featureId, row.featurePart)
    )

  final case class Loaded(header: CommentSql.HeaderRow, comments: List[CommentSql.CommentRow])

  /** The thread's rows from one snapshot; None when it doesn't exist. Nothing is decoded yet. */
  def load(id: ThreadId): ConnectionIO[Option[Loaded]] =
    CommentSql.threadRows(id.value).to[List].map { rows =>
      rows.headOption.map { case (header, _) => Loaded(header, rows.flatMap(_._2)) }
    }

  /** The thread as it is shown to `viewer`; None when it doesn't exist. The status is not checked. */
  def detail(id: ThreadId, viewer: Option[UserId]): ConnectionIO[Option[(CommentSql.HeaderRow, ThreadDetail)]] =
    load(id).map(_.map(l => (l.header, build(l, id, viewer))))

  def build(loaded: Loaded, id: ThreadId, viewer: Option[UserId]): ThreadDetail = {
    val header = loaded.header
    val views = Timeline.shown(loaded.comments.map(view(_, viewer)))(_.status)
    ThreadDetail(
      id,
      stored("accession", Accession.from(header.accession)),
      stored("sequence name", SequenceName.from(header.sequence)),
      stored("span", Span.from(header.start, header.end)),
      featureContext(header.featureSet, header.featureId, header.featurePart, header.featureLabel),
      header.commentCount,
      header.createdAt,
      header.lastActivityAt,
      views
    )
  }

  def view(row: CommentSql.CommentRow, viewer: Option[UserId]): CommentView = {
    val status = stored("comment status", CommentStatus.fromDb(row.status).toRight(row.status))
    val visible = status == CommentStatus.Visible
    val revision = stored("revision", Revision.from(row.revision))
    CommentView(
      id = CommentId(row.id),
      status = status,
      body = Option.when(visible)(stored("body", CommentBody.from(row.body))),
      author = Option.when(visible)(author(row)),
      revision = Option.when(visible)(revision),
      editedAt = row.editedAt.filter(_ => visible && revision != Revision.First),
      createdAt = row.createdAt,
      // A deleted account owns nothing, even if a stale viewer id reached here.
      mine = visible && row.authorStatus != "deleted" && viewer.contains(UserId(row.authorId))
    )
  }

  private def author(row: CommentSql.CommentRow): Author =
    if (row.authorStatus == "deleted") Author.DeletedUser
    else
      Author.Named(
        stored("display name", row.authorName.toRight("missing display name").flatMap(DisplayName.from(_)))
      )

  def isVisible(status: String): Boolean = ThreadStatus.fromDb(status).contains(ThreadStatus.Visible)
}
