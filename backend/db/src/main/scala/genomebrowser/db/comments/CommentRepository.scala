package genomebrowser.db.comments

import cats.effect.MonadCancelThrow
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.UserId
import genomebrowser.domain.comments.ThreadId

trait CommentRepository[F[_]] {

  /** A hidden thread is `Gone`, like a deleted one. `viewer` only decides `mine`. */
  def thread(id: ThreadId, viewer: Option[UserId]): F[ThreadLookup]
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
    }
}
