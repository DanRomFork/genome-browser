package genomebrowser.cli.demo

import cats.effect.IO
import doobie.Transactor
import genomebrowser.db.accounts.{AccountService, AdminAccounts, SessionService}
import genomebrowser.db.annotation.AnnotationIndexes
import genomebrowser.db.comments.{CommentAdmin, CommentRepository, CommentService}

/** The services the seeder drives. Every one of them takes its `now` from `clock`. */
final case class DemoServices(
    admin: AdminAccounts[IO],
    accounts: AccountService[IO],
    sessions: SessionService[IO],
    comments: CommentService[IO],
    repository: CommentRepository[IO],
    moderation: CommentAdmin[IO],
    clock: DemoClock
)

object DemoServices {

  /** `accounts` is built by the caller (it is effectful) around the same clock. */
  def database(
      xa: Transactor[IO],
      accounts: AccountService[IO],
      clock: DemoClock,
      indexes: AnnotationIndexes[IO]
  ): DemoServices =
    DemoServices(
      AdminAccounts.database[IO](xa, clock.now),
      accounts,
      SessionService.database[IO](xa, clock.now),
      CommentService.database[IO](xa, clock.now, indexes),
      CommentRepository.database[IO](xa),
      CommentAdmin.database[IO](xa, clock.now),
      clock
    )
}
