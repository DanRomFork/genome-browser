package genomebrowser.db.comments

import cats.effect.MonadCancelThrow
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.Span
import genomebrowser.domain.accounts.{DisplayName, UserId}
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.*

trait CommentRepository[F[_]] {

  /** A hidden thread is `Gone`, like a deleted one. `viewer` only decides `mine`. */
  def thread(id: ThreadId, viewer: Option[UserId]): F[ThreadLookup]

  /** Visible threads overlapping `[start, end)` clamped to the sequence, or bins when more than 500 overlap. The caller
    * has checked `start <= end`.
    */
  def markers(assembly: Accession, sequence: SequenceName, start: Long, end: Long): F[MarkersResult]

  /** Visible threads anchored on the assembly, newest activity first, one page after `after`. None: unknown assembly.
    */
  def listThreads(assembly: Accession, after: Option[ThreadCursor]): F[Option[ThreadPage]]

  /** Every version of a visible comment, oldest first, the current one last. A deleted or hidden comment is `Gone`. */
  def revisions(id: CommentId): F[RevisionsLookup]
}

object CommentRepository {
  def database[F[_]: MonadCancelThrow](xa: Transactor[F]): CommentRepository[F] =
    new CommentRepository[F] {
      override def thread(id: ThreadId, viewer: Option[UserId]): F[ThreadLookup] = {
        // One statement, so the header and the comments come from one snapshot.
        val read: ConnectionIO[ThreadLookup] = ThreadLoader.load(id).map {
          case None                                                => ThreadLookup.NotFound
          case Some(l) if !ThreadLoader.isVisible(l.header.status) => ThreadLookup.Gone
          case Some(l) => ThreadLookup.Found(ThreadLoader.build(l, id, viewer))
        }
        read.transact(xa)
      }

      override def markers(
          assembly: Accession,
          sequence: SequenceName,
          start: Long,
          end: Long
      ): F[MarkersResult] = {
        val read: ConnectionIO[MarkersResult] =
          CommentSql.assemblyId(assembly.value).option.flatMap {
            case None        => (MarkersResult.UnknownAssembly: MarkersResult).pure[ConnectionIO]
            case Some(asmId) =>
              CommentSql.resolveSequence(asmId, sequence.value).option.flatMap {
                case None      => (MarkersResult.UnknownSequence: MarkersResult).pure[ConnectionIO]
                case Some(seq) =>
                  ThreadLoader.stored("region", MarkerRegion.clamp(start, end, seq.length)) match {
                    case None         => (MarkersResult.Threads(Nil): MarkersResult).pure[ConnectionIO]
                    case Some(region) => markersIn(seq.id, region)
                  }
              }
          }
        read.transact(xa)
      }

      override def listThreads(assembly: Accession, after: Option[ThreadCursor]): F[Option[ThreadPage]] = {
        val read: ConnectionIO[Option[ThreadPage]] =
          CommentSql.assemblyId(assembly.value).option.flatMap {
            case None        => none[ThreadPage].pure[ConnectionIO]
            case Some(asmId) =>
              val rows = after match {
                case None    => CommentSql.threadPageFirst(asmId)
                case Some(c) => CommentSql.threadPageAfter(asmId, c.lastActivityAt, c.id.value)
              }
              rows.to[List].map { all =>
                val page = all.take(CommentPolicy.ThreadPageSize).map(summary)
                val next =
                  if (all.size > CommentPolicy.ThreadPageSize)
                    page.lastOption.map(t => ThreadCursor(t.lastActivityAt, t.id))
                  else None
                Some(ThreadPage(page, next))
              }
          }
        read.transact(xa)
      }

      override def revisions(id: CommentId): F[RevisionsLookup] =
        CommentSql
          .commentRevisions(id.value)
          .to[List]
          .map[RevisionsLookup] {
            case Nil                                                   => RevisionsLookup.NotFound
            case rows if rows.head._1 != CommentStatus.Visible.dbValue => RevisionsLookup.Gone
            case rows                                                  =>
              RevisionsLookup.Found(rows.map { case (_, revision, body, createdAt) =>
                CommentRevision(
                  ThreadLoader.stored("revision", Revision.from(revision)),
                  ThreadLoader.stored("comment body", CommentBody.from(body)),
                  createdAt
                )
              })
          }
          .transact(xa)

      // Two statements under READ COMMITTED: a thread hidden or deleted between them can leave bins summing to 500 or
      // fewer (even none). Accepted: the track just redraws slightly stale bins. Both statements scan every overlapping
      // anchor (the gist index can't supply the ORDER BY); fine at prototype scale, revisit with a count-first probe.
      private def markersIn(sequenceId: Long, region: Span): ConnectionIO[MarkersResult] =
        CommentSql.markerThreads(sequenceId, region.start, region.end).to[List].flatMap { rows =>
          if (rows.size <= CommentPolicy.MarkerThreadLimit)
            (MarkersResult.Threads(rows.map(summary)): MarkersResult).pure[ConnectionIO]
          else {
            val width = MarkerRegion.binWidth(region)
            CommentSql.markerBins(sequenceId, region.start, region.end, width).to[List].map { bins =>
              MarkersResult.Bins(bins.map { case (index, count) =>
                MarkerBin(MarkerRegion.bin(region, width, index), count)
              })
            }
          }
        }

      private def summary(row: CommentSql.MarkerRow): ThreadSummary =
        ThreadSummary(
          ThreadId(row.id),
          ThreadLoader.stored("sequence name", SequenceName.from(row.sequence)),
          ThreadLoader.stored("span", Span.from(row.start, row.end)),
          row.commentCount,
          row.createdAt,
          row.lastActivityAt,
          row.preview.getOrElse(throw new IllegalStateException(s"corrupt preview: missing on thread ${row.id}")),
          if (row.authorStatus == "deleted") Author.DeletedUser
          else
            Author.Named(
              ThreadLoader.stored(
                "display name",
                row.authorName.toRight("missing display name").flatMap(DisplayName.from(_))
              )
            ),
          row.featureLabel
        )
    }
}
