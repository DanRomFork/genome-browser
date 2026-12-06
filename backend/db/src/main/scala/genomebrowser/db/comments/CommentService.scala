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
              case None          => insert(author, request, r, requested, at, openingComment)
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
