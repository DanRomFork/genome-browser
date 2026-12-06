package genomebrowser.db.comments

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.comments.{CommentId, CommentStatus, ThreadId, ThreadStatus}

import java.time.Instant

trait CommentAdmin[F[_]] {

  /** Moderation hide. Repeating it is a no-op; a deleted comment stays deleted. */
  def hide(id: CommentId): F[HideCommentResult]
}

object CommentAdmin {
  def database[F[_]: Async](xa: Transactor[F], now: F[Instant]): CommentAdmin[F] =
    new CommentAdmin[F] {
      override def hide(id: CommentId): F[HideCommentResult] =
        now.flatMap(at => hideTx(id, at).transact(xa))
    }

  // Lock order: thread, comment. No user lock, and the order matches the user-lock paths from the thread on.
  private def hideTx(id: CommentId, at: Instant): ConnectionIO[HideCommentResult] =
    CommentSql.commentThread(id.value).option.flatMap {
      case None           => (HideCommentResult.NotFound: HideCommentResult).pure[ConnectionIO]
      case Some(threadId) =>
        for {
          threadStatus <- CommentSql.lockThread(threadId).unique
          locked <- CommentSql.lockComment(id.value).unique
          result <-
            if (locked._2 == CommentStatus.Deleted.dbValue)
              (HideCommentResult.IsDeleted: HideCommentResult).pure[ConnectionIO]
            else if (locked._2 == CommentStatus.Hidden.dbValue)
              (HideCommentResult.AlreadyHidden(status(threadStatus)): HideCommentResult).pure[ConnectionIO]
            else
              CommentSql.markHidden(id.value, at).run *>
                CommentService.refreshThread(ThreadId(threadId), None) *>
                CommentSql.lockThread(threadId).unique.map(s => HideCommentResult.Hidden(status(s)): HideCommentResult)
        } yield result
    }

  private def status(raw: String): ThreadStatus =
    ThreadStatus.fromDb(raw).getOrElse(throw new IllegalStateException(s"unknown thread status $raw"))
}
