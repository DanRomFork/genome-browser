package genomebrowser.db.comments

import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.domain.comments.CommentPolicy

import java.time.Instant
import java.util.UUID

// Coordinates are bigint parameters, so the gist index on (sequence_id, span) is usable.
private[db] object CommentSql {
  final case class SequenceRow(id: Long, name: String, length: Long)

  final case class OriginRow(
      status: String,
      createdBy: Long,
      accession: String,
      sequence: String,
      start: Long,
      end: Long,
      featureSet: Option[String],
      featureId: Option[String],
      featureType: Option[String],
      featureLabel: Option[String],
      body: String
  )

  final case class CommentOriginRow(threadId: UUID, authorId: Long, body: String, status: String)

  final case class CountsRow(
      visible: Int,
      hidden: Int,
      firstVisibleBody: Option[String],
      firstVisibleAuthor: Option[Long]
  )

  final case class HeaderRow(
      status: String,
      accession: String,
      sequence: String,
      start: Long,
      end: Long,
      featureSet: Option[String],
      featureId: Option[String],
      featureType: Option[String],
      featureLabel: Option[String],
      commentCount: Int,
      createdAt: Instant,
      lastActivityAt: Instant
  )

  final case class CommentRow(
      id: UUID,
      authorId: Long,
      authorStatus: String,
      authorName: Option[String],
      body: String,
      status: String,
      revision: Int,
      editedAt: Option[Instant],
      createdAt: Instant
  )

  final case class EditLockRow(authorId: Long, status: String, body: String, revision: Int)

  final case class MarkerRow(
      id: UUID,
      sequence: String,
      start: Long,
      end: Long,
      commentCount: Int,
      createdAt: Instant,
      lastActivityAt: Instant,
      preview: Option[String],
      authorStatus: String,
      authorName: Option[String],
      featureLabel: Option[String]
  )

  // Lock order: app_user row, then thread row, then comment rows. NO KEY UPDATE still lets other users' FK checks through.
  def lockActiveUser(userId: Long): Query0[Long] =
    sql"SELECT id FROM app_user WHERE id = $userId AND status = 'active' FOR NO KEY UPDATE".query[Long]

  // Any status: deleting a comment does not refund the limit. Served by comment_author_created.
  def recentCommentTimes(authorId: Long, after: Instant): Query0[Instant] =
    sql"SELECT created_at FROM comment WHERE author_id = $authorId AND created_at > $after ORDER BY created_at"
      .query[Instant]

  def assemblyId(accession: String): Query0[Long] =
    sql"SELECT id FROM assembly WHERE accession = $accession".query[Long]

  // The canonical name wins over an alias that happens to equal it.
  def resolveSequence(assemblyId: Long, name: String): Query0[SequenceRow] =
    sql"""SELECT id, name, length FROM sequence
          WHERE assembly_id = $assemblyId AND (name = $name OR $name = ANY (aliases))
          ORDER BY (name = $name) DESC LIMIT 1""".query[SequenceRow]

  def annotationSetId(assemblyId: Long, slug: String): Query0[Long] =
    sql"SELECT id FROM annotation_set WHERE assembly_id = $assemblyId AND slug = $slug".query[Long]

  // The thread as created: its original anchor and its opening comment.
  def threadOrigin(id: UUID): Query0[OriginRow] =
    sql"""SELECT t.status, t.created_by, asm.accession, s.name, lower(a.span), upper(a.span),
                 aset.slug, t.feature_id, t.feature_type, t.feature_label,
                 (SELECT COALESCE(r.body, c.body) FROM comment c
                  LEFT JOIN comment_revision r ON r.comment_id = c.id AND r.revision = 1
                  WHERE c.thread_id = t.id ORDER BY c.seq LIMIT 1)
          FROM thread t
          JOIN anchor_version a ON a.thread_id = t.id AND a.method = 'original'
          JOIN assembly asm ON asm.id = a.assembly_id
          JOIN sequence s ON s.id = a.sequence_id
          LEFT JOIN annotation_set aset ON aset.id = t.feature_set_id
          WHERE t.id = $id""".query[OriginRow]

  def insertThread(
      id: UUID,
      createdBy: Long,
      now: Instant,
      preview: String,
      featureSetId: Option[Long],
      featureId: Option[String],
      featureType: Option[String],
      featureLabel: Option[String]
  ): Update0 =
    sql"""INSERT INTO thread (id, created_by, created_at, last_activity_at, status, comment_count, preview,
                              preview_author_id, feature_set_id, feature_id, feature_type, feature_label)
          VALUES ($id, $createdBy, $now, $now, 'visible', 1, $preview, $createdBy,
                  $featureSetId, $featureId, $featureType, $featureLabel)
          ON CONFLICT (id) DO NOTHING""".update

  def insertAnchor(threadId: UUID, assemblyId: Long, sequenceId: Long, start: Long, end: Long, now: Instant): Update0 =
    sql"""INSERT INTO anchor_version (thread_id, assembly_id, sequence_id, span, method, created_at, is_current, thread_visible)
          VALUES ($threadId, $assemblyId, $sequenceId, int8range($start, $end), 'original', $now, true, true)""".update

  def insertComment(id: UUID, threadId: UUID, authorId: Long, body: String, now: Instant): Update0 =
    sql"""INSERT INTO comment (id, thread_id, author_id, body, status, created_at)
          VALUES ($id, $threadId, $authorId, $body, 'visible', $now)
          ON CONFLICT (id) DO NOTHING""".update

  def threadCounts(threadId: UUID): Query0[CountsRow] =
    sql"""SELECT count(*) FILTER (WHERE c.status = 'visible')::integer,
                 count(*) FILTER (WHERE c.status = 'hidden')::integer,
                 (SELECT v.body FROM comment v WHERE v.thread_id = $threadId AND v.status = 'visible' ORDER BY v.seq LIMIT 1),
                 (SELECT v.author_id FROM comment v WHERE v.thread_id = $threadId AND v.status = 'visible' ORDER BY v.seq LIMIT 1)
          FROM comment c WHERE c.thread_id = $threadId""".query[CountsRow]

  // The activity time only moves forward, and only when a time is given (a new comment).
  def updateThreadDerived(
      threadId: UUID,
      status: String,
      count: Int,
      preview: Option[String],
      previewAuthor: Option[Long],
      activityAt: Option[Instant]
  ): Update0 =
    sql"""UPDATE thread SET status = $status, comment_count = $count, preview = $preview,
                 preview_author_id = $previewAuthor,
                 last_activity_at = GREATEST(last_activity_at, COALESCE($activityAt::timestamptz, last_activity_at))
          WHERE id = $threadId""".update

  def lockThread(id: UUID): Query0[String] =
    sql"SELECT status FROM thread WHERE id = $id FOR UPDATE".query[String]

  def commentOrigin(id: UUID): Query0[CommentOriginRow] =
    // The body as first sent: revision 1 of the history once the comment has been edited.
    sql"""SELECT c.thread_id, c.author_id, COALESCE(r.body, c.body), c.status
          FROM comment c LEFT JOIN comment_revision r ON r.comment_id = c.id AND r.revision = 1
          WHERE c.id = $id""".query[CommentOriginRow]

  def commentThread(id: UUID): Query0[UUID] =
    sql"SELECT thread_id FROM comment WHERE id = $id".query[UUID]

  def lockComment(id: UUID): Query0[(Long, String)] =
    sql"SELECT author_id, status FROM comment WHERE id = $id FOR UPDATE".query[(Long, String)]

  def lockCommentForEdit(id: UUID): Query0[EditLockRow] =
    sql"SELECT author_id, status, body, revision FROM comment WHERE id = $id FOR UPDATE".query[EditLockRow]

  // Copies the current version into the history; it must run before updateBody.
  def archiveRevision(id: UUID): Update0 =
    sql"""INSERT INTO comment_revision (comment_id, revision, body, created_at)
          SELECT id, revision, body, COALESCE(edited_at, created_at) FROM comment WHERE id = $id""".update

  // edited_at only moves forward, so a clock behind the last edit cannot break edited_at >= created_at.
  def updateBody(id: UUID, body: String, expected: Int, now: Instant): Update0 =
    sql"""UPDATE comment SET body = $body, revision = revision + 1,
                 edited_at = GREATEST($now::timestamptz, COALESCE(edited_at, created_at))
          WHERE id = $id AND revision = $expected""".update

  // Keeps hidden_at when the comment was hidden first.
  def markDeleted(id: UUID, now: Instant): Update0 =
    sql"UPDATE comment SET status = 'deleted', deleted_at = $now WHERE id = $id".update

  def markHidden(id: UUID, now: Instant): Update0 =
    sql"UPDATE comment SET status = 'hidden', hidden_at = $now WHERE id = $id".update

  def commentRow(id: UUID): Query0[CommentRow] =
    sql"""SELECT c.id, c.author_id, u.status, u.display_name, c.body, c.status, c.revision, c.edited_at, c.created_at
          FROM comment c JOIN app_user u ON u.id = c.author_id WHERE c.id = $id""".query[CommentRow]

  // The history and the current version in one statement, so both come from one snapshot. The status repeats on every
  // row; no rows means no such comment.
  def commentRevisions(id: UUID): Query0[(String, Int, String, Instant)] =
    sql"""SELECT c.status, r.revision, r.body, r.created_at
          FROM comment c
          CROSS JOIN LATERAL (
            SELECT v.revision, v.body, v.created_at FROM comment_revision v WHERE v.comment_id = c.id
            UNION ALL
            SELECT c.revision, c.body, COALESCE(c.edited_at, c.created_at)
          ) r
          WHERE c.id = $id
          ORDER BY r.revision""".query[(String, Int, String, Instant)]

  // Header and comments in one statement, so both come from one snapshot. The header uses the current anchor on the
  // assembly the thread was created on. A thread without comments yields one row with no comment.
  def threadRows(id: UUID): Query0[(HeaderRow, Option[CommentRow])] =
    sql"""SELECT t.status, asm.accession, s.name, lower(a.span), upper(a.span),
                 aset.slug, t.feature_id, t.feature_type, t.feature_label,
                 t.comment_count, t.created_at, t.last_activity_at,
                 c.id, c.author_id, u.status, u.display_name, c.body, c.status, c.revision, c.edited_at, c.created_at
          FROM thread t
          JOIN anchor_version o ON o.thread_id = t.id AND o.method = 'original'
          JOIN anchor_version a ON a.thread_id = t.id AND a.assembly_id = o.assembly_id AND a.is_current
          JOIN assembly asm ON asm.id = a.assembly_id
          JOIN sequence s ON s.id = a.sequence_id
          LEFT JOIN annotation_set aset ON aset.id = t.feature_set_id
          LEFT JOIN comment c ON c.thread_id = t.id
          LEFT JOIN app_user u ON u.id = c.author_id
          WHERE t.id = $id
          ORDER BY c.seq""".query[(HeaderRow, Option[CommentRow])]

  // One row more than the cap or page size tells the caller to switch to bins or that a next page exists. A literal,
  // not a bind parameter, so the limits follow CommentPolicy without changing the statements' parameter lists.
  private def limitOneOver(n: Int): Fragment = Fragment.const(s"LIMIT ${n + 1}")

  def markerThreads(sequenceId: Long, lo: Long, hi: Long): Query0[MarkerRow] =
    (sql"""SELECT t.id, s.name, lower(a.span), upper(a.span), t.comment_count, t.created_at, t.last_activity_at,
                 t.preview, u.status, u.display_name, t.feature_label
          FROM anchor_version a
          JOIN thread t ON t.id = a.thread_id
          JOIN sequence s ON s.id = a.sequence_id
          JOIN app_user u ON u.id = t.preview_author_id
          WHERE a.is_current AND a.thread_visible AND a.sequence_id = $sequenceId AND a.span && int8range($lo, $hi)
          ORDER BY lower(a.span), upper(a.span), t.id
          """ ++ limitOneOver(CommentPolicy.MarkerThreadLimit)).query[MarkerRow]

  // Two statements, not `IS NULL OR`, so the planner can use thread_activity. For a small assembly beside a large
  // one, the index scan filters out the other assemblies' threads, so a page can cost O(all threads); fine at
  // prototype scale.
  def threadPageFirst(assemblyId: Long): Query0[MarkerRow] =
    (sql"""SELECT t.id, s.name, lower(a.span), upper(a.span), t.comment_count, t.created_at, t.last_activity_at,
                 t.preview, u.status, u.display_name, t.feature_label
          FROM thread t
          JOIN anchor_version a ON a.thread_id = t.id AND a.is_current AND a.assembly_id = $assemblyId
          JOIN sequence s ON s.id = a.sequence_id
          JOIN app_user u ON u.id = t.preview_author_id
          WHERE t.status = 'visible'
          ORDER BY t.last_activity_at DESC, t.id DESC
          """ ++ limitOneOver(CommentPolicy.ThreadPageSize)).query[MarkerRow]

  def threadPageAfter(assemblyId: Long, at: Instant, id: UUID): Query0[MarkerRow] =
    (sql"""SELECT t.id, s.name, lower(a.span), upper(a.span), t.comment_count, t.created_at, t.last_activity_at,
                 t.preview, u.status, u.display_name, t.feature_label
          FROM thread t
          JOIN anchor_version a ON a.thread_id = t.id AND a.is_current AND a.assembly_id = $assemblyId
          JOIN sequence s ON s.id = a.sequence_id
          JOIN app_user u ON u.id = t.preview_author_id
          WHERE t.status = 'visible' AND (t.last_activity_at, t.id) < ($at::timestamptz, $id::uuid)
          ORDER BY t.last_activity_at DESC, t.id DESC
          """ ++ limitOneOver(CommentPolicy.ThreadPageSize)).query[MarkerRow]

  def markerBins(sequenceId: Long, lo: Long, hi: Long, width: Long): Query0[(Long, Int)] =
    sql"""SELECT (greatest(lower(a.span), $lo) - $lo) / $width, count(*)::integer
          FROM anchor_version a
          WHERE a.is_current AND a.thread_visible AND a.sequence_id = $sequenceId AND a.span && int8range($lo, $hi)
          GROUP BY 1 ORDER BY 1""".query[(Long, Int)]
}
