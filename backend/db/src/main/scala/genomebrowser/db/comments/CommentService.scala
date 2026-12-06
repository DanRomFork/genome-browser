package genomebrowser.db.comments

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.Span
import genomebrowser.domain.accounts.UserId
import genomebrowser.domain.catalog.SequenceName
import genomebrowser.domain.comments.*

import java.time.Instant
import java.util.UUID

trait CommentService[F[_]] {

  /** Idempotent on the thread id (D12): the same id with the same content replays, different content conflicts, and a
    * removed thread is gone whatever the content.
    */
  def createThread(author: UserId, request: NewThread): F[CreateThreadResult]

  /** Idempotent on the comment id: same thread, author and body replays, anything else conflicts. */
  def reply(author: UserId, thread: ThreadId, request: NewReply): F[ReplyResult]

  /** Only the author deletes; repeating the delete is a no-op. */
  def deleteComment(who: UserId, id: CommentId): F[DeleteCommentResult]

  /** Only the author edits a visible comment. The same body is a no-op whatever `expected` says, so a retried edit
    * succeeds; otherwise `expected` must be the current revision. The thread's last activity does not move.
    */
  def editComment(who: UserId, id: CommentId, edit: CommentEdit): F[EditCommentResult]
}

object CommentService {
  def database[F[_]: Async](xa: Transactor[F], now: F[Instant]): CommentService[F] =
    new CommentService[F] {
      override def createThread(author: UserId, request: NewThread): F[CreateThreadResult] =
        for {
          at <- now
          openingComment <- Async[F].delay(UUID.randomUUID())
          result <- create(author, request, at, openingComment).transact(xa)
        } yield result

      override def reply(author: UserId, thread: ThreadId, request: NewReply): F[ReplyResult] =
        now.flatMap(at => replyTx(author, thread, request, at).transact(xa))

      override def deleteComment(who: UserId, id: CommentId): F[DeleteCommentResult] =
        now.flatMap(at => deleteTx(who, id, at).transact(xa))

      override def editComment(who: UserId, id: CommentId, edit: CommentEdit): F[EditCommentResult] =
        now.flatMap(at => editTx(who, id, edit, at).transact(xa))
    }

  // Lock order: app_user, thread, comment.
  private def replyTx(
      author: UserId,
      thread: ThreadId,
      request: NewReply,
      at: Instant
  ): ConnectionIO[ReplyResult] =
    CommentSql.lockActiveUser(author.value).option.flatMap {
      case None    => (ReplyResult.NotSignedIn: ReplyResult).pure[ConnectionIO]
      case Some(_) =>
        CommentSql.lockThread(thread.value).option.flatMap {
          case None               => (ReplyResult.ThreadNotFound: ReplyResult).pure[ConnectionIO]
          case Some(threadStatus) =>
            val requested = CommentOrigin(thread, author, request.body)
            existingReply(request.id, requested, author, ThreadLoader.isVisible(threadStatus)).flatMap {
              case Some(outcome)                                 => outcome.pure[ConnectionIO]
              case None if !ThreadLoader.isVisible(threadStatus) =>
                (ReplyResult.ThreadGone: ReplyResult).pure[ConnectionIO]
              case None =>
                rateLimit(author, at).flatMap {
                  case Some(retryAfter) => (ReplyResult.RateLimited(retryAfter): ReplyResult).pure[ConnectionIO]
                  case None             =>
                    CommentSql
                      .insertComment(request.id.value, thread.value, author.value, request.body.value, at)
                      .run
                      .flatMap { inserted =>
                        if (inserted == 1)
                          refreshThread(thread, Some(at)) *> replyView(request.id, author).map(ReplyResult.Created(_))
                        else
                          // Another user's transaction won the comment id and has committed; this statement now sees it.
                          existingReply(request.id, requested, author, ThreadLoader.isVisible(threadStatus)).map(
                            _.getOrElse(
                              throw new IllegalStateException(
                                s"comment ${request.id.value} conflicted but is not found"
                              )
                            )
                          )
                      }
                }
            }
        }
    }

  // Runs under the author's row lock, so one user's parallel posts are counted one after the other.
  private def rateLimit(author: UserId, at: Instant): ConnectionIO[Option[Long]] = {
    val limit = CommentPolicy.NewCommentLimit
    CommentSql.recentCommentTimes(author.value, at.minus(limit.window)).to[List].map(limit.decide(_, at))
  }

  // None: the comment id is free.
  private def existingReply(
      id: CommentId,
      requested: CommentOrigin,
      author: UserId,
      threadVisible: Boolean
  ): ConnectionIO[Option[ReplyResult]] =
    CommentSql.commentOrigin(id.value).option.flatMap {
      case None      => none[ReplyResult].pure[ConnectionIO]
      case Some(row) =>
        val stored = CommentOrigin(
          ThreadId(row.threadId),
          UserId(row.authorId),
          ThreadLoader.stored("body", CommentBody.from(row.body))
        )
        if (stored != requested) Option(ReplyResult.Conflict: ReplyResult).pure[ConnectionIO]
        else if (threadVisible && row.status == CommentStatus.Visible.dbValue)
          replyView(id, author).map(v => Option(ReplyResult.Replayed(v): ReplyResult))
        else Option(ReplyResult.CommentGone: ReplyResult).pure[ConnectionIO]
    }

  private def replyView(id: CommentId, viewer: UserId): ConnectionIO[CommentView] =
    CommentSql.commentRow(id.value).unique.map(ThreadLoader.view(_, Some(viewer)))

  private def deleteTx(who: UserId, id: CommentId, at: Instant): ConnectionIO[DeleteCommentResult] =
    CommentSql.lockActiveUser(who.value).option.flatMap {
      case None    => (DeleteCommentResult.NotSignedIn: DeleteCommentResult).pure[ConnectionIO]
      case Some(_) =>
        CommentSql.commentThread(id.value).option.flatMap {
          case None           => (DeleteCommentResult.NotFound: DeleteCommentResult).pure[ConnectionIO]
          case Some(threadId) =>
            for {
              _ <- CommentSql.lockThread(threadId).unique
              locked <- CommentSql.lockComment(id.value).unique
              result <-
                if (locked._1 != who.value) (DeleteCommentResult.NotAuthor: DeleteCommentResult).pure[ConnectionIO]
                else if (locked._2 == CommentStatus.Deleted.dbValue)
                  (DeleteCommentResult.Deleted: DeleteCommentResult).pure[ConnectionIO]
                else
                  CommentSql.markDeleted(id.value, at).run *> refreshThread(ThreadId(threadId), None).as(
                    DeleteCommentResult.Deleted: DeleteCommentResult
                  )
            } yield result
        }
    }

  private def editTx(who: UserId, id: CommentId, edit: CommentEdit, at: Instant): ConnectionIO[EditCommentResult] =
    CommentSql.lockActiveUser(who.value).option.flatMap {
      case None    => (EditCommentResult.NotSignedIn: EditCommentResult).pure[ConnectionIO]
      case Some(_) =>
        CommentSql.commentThread(id.value).option.flatMap {
          case None           => (EditCommentResult.NotFound: EditCommentResult).pure[ConnectionIO]
          case Some(threadId) =>
            for {
              _ <- CommentSql.lockThread(threadId).unique
              locked <- CommentSql.lockCommentForEdit(id.value).unique
              result <-
                if (locked.authorId != who.value) (EditCommentResult.NotAuthor: EditCommentResult).pure[ConnectionIO]
                else if (locked.status != CommentStatus.Visible.dbValue)
                  (EditCommentResult.Gone: EditCommentResult).pure[ConnectionIO]
                else if (locked.body == edit.body.value)
                  replyView(id, who).map(EditCommentResult.Unchanged(_): EditCommentResult)
                else if (locked.revision != edit.expected.value)
                  (EditCommentResult.Stale: EditCommentResult).pure[ConnectionIO]
                else
                  for {
                    _ <- CommentSql.archiveRevision(id.value).run
                    updated <- CommentSql.updateBody(id.value, edit.body.value, locked.revision, at).run
                    _ = if (updated != 1) throw new IllegalStateException(s"comment ${id.value} changed under its lock")
                    _ <- refreshThread(ThreadId(threadId), None)
                    view <- replyView(id, who)
                  } yield EditCommentResult.Edited(view): EditCommentResult
            } yield result
        }
    }

  private final case class Resolved(
      assemblyId: Long,
      sequenceId: Long,
      sequence: SequenceName,
      span: Span,
      setId: Option[Long]
  )

  private def create(
      author: UserId,
      request: NewThread,
      at: Instant,
      openingComment: UUID
  ): ConnectionIO[CreateThreadResult] =
    CommentSql.lockActiveUser(author.value).option.flatMap {
      case None    => (CreateThreadResult.NotSignedIn: CreateThreadResult).pure[ConnectionIO]
      case Some(_) =>
        resolve(request).flatMap {
          case Left(message) => (CreateThreadResult.Invalid(message): CreateThreadResult).pure[ConnectionIO]
          case Right(r)      =>
            val requested =
              ThreadOrigin(author, request.assembly, r.sequence, r.span, request.body, request.featureContext)
            existing(request.id, requested, author).flatMap {
              case Some(outcome) => outcome.pure[ConnectionIO]
              case None          =>
                rateLimit(author, at).flatMap {
                  case Some(retryAfter) =>
                    (CreateThreadResult.RateLimited(retryAfter): CreateThreadResult).pure[ConnectionIO]
                  case None => insert(author, request, r, requested, at, openingComment)
                }
            }
        }
    }

  private def resolve(request: NewThread): ConnectionIO[Either[String, Resolved]] =
    CommentSql.assemblyId(request.assembly.value).option.flatMap {
      case None =>
        s"No assembly with accession ${request.assembly.value}".asLeft[Resolved].pure[ConnectionIO]
      case Some(assemblyId) =>
        CommentSql.resolveSequence(assemblyId, request.sequence.value).option.flatMap {
          case None =>
            s"No sequence named ${request.sequence.value} on this assembly".asLeft[Resolved].pure[ConnectionIO]
          case Some(seq) =>
            Span.within(request.start, request.end, seq.length) match {
              case Left(error) => error.message.asLeft[Resolved].pure[ConnectionIO]
              case Right(span) =>
                val name = ThreadLoader.stored("sequence name", SequenceName.from(seq.name))
                request.featureContext match {
                  case None => Resolved(assemblyId, seq.id, name, span, None).asRight[String].pure[ConnectionIO]
                  case Some(feature) =>
                    CommentSql.annotationSetId(assemblyId, feature.annotationSet.value).option.map {
                      case None =>
                        s"No annotation set ${feature.annotationSet.value} on this assembly".asLeft[Resolved]
                      case setId => Resolved(assemblyId, seq.id, name, span, setId).asRight[String]
                    }
                }
            }
        }
    }

  // None: the id is free. A removed thread is Gone whatever the content, so that comes before the comparison.
  private def existing(
      id: ThreadId,
      requested: ThreadOrigin,
      author: UserId
  ): ConnectionIO[Option[CreateThreadResult]] =
    CommentSql.threadOrigin(id.value).option.flatMap {
      case None                                             => none[CreateThreadResult].pure[ConnectionIO]
      case Some(row) if !ThreadLoader.isVisible(row.status) =>
        Option(CreateThreadResult.Gone: CreateThreadResult).pure[ConnectionIO]
      case Some(row) if ThreadLoader.origin(row) != requested =>
        Option(CreateThreadResult.Conflict: CreateThreadResult).pure[ConnectionIO]
      case Some(_) =>
        loadDetail(id, author).map(detail => Option(CreateThreadResult.Replayed(detail): CreateThreadResult))
    }

  private def loadDetail(id: ThreadId, viewer: UserId): ConnectionIO[ThreadDetail] =
    ThreadLoader.detail(id, Some(viewer)).map {
      case Some((_, detail)) => detail
      case None              => throw new IllegalStateException(s"thread ${id.value} vanished within its transaction")
    }

  private def insert(
      author: UserId,
      request: NewThread,
      r: Resolved,
      requested: ThreadOrigin,
      at: Instant,
      openingComment: UUID
  ): ConnectionIO[CreateThreadResult] = {
    val feature = request.featureContext
    for {
      inserted <- CommentSql
        .insertThread(
          request.id.value,
          author.value,
          at,
          Preview.of(request.body),
          r.setId,
          feature.map(_.featureId),
          feature.map(_.featureType),
          feature.map(_.label)
        )
        .run
      outcome <-
        if (inserted == 1)
          for {
            _ <- CommentSql.insertAnchor(request.id.value, r.assemblyId, r.sequenceId, r.span.start, r.span.end, at).run
            _ <- CommentSql.insertComment(openingComment, request.id.value, author.value, request.body.value, at).run
            detail <- loadDetail(request.id, author)
          } yield CreateThreadResult.Created(detail): CreateThreadResult
        else
          // Another user's transaction won the primary key and has committed; this statement now sees its row.
          existing(request.id, requested, author).map(
            _.getOrElse(throw new IllegalStateException(s"thread ${request.id.value} conflicted but is not visible"))
          )
    } yield outcome
  }

  /** Rewrites the columns derived from a thread's comments, under the thread row lock held by the caller.
    * `newCommentAt` is Some only when a comment was just added, and moves `last_activity_at` forward.
    */
  private[comments] def refreshThread(threadId: ThreadId, newCommentAt: Option[Instant]): ConnectionIO[Unit] =
    CommentSql.threadCounts(threadId.value).unique.flatMap { counts =>
      val status = ThreadStatus.of(counts.visible, counts.hidden)
      val preview = counts.firstVisibleBody.map(b => Preview.of(ThreadLoader.stored("body", CommentBody.from(b))))
      CommentSql
        .updateThreadDerived(
          threadId.value,
          status.dbValue,
          counts.visible,
          preview,
          counts.firstVisibleAuthor,
          newCommentAt
        )
        .run
        .void
    }
}
