package genomebrowser.db.accounts

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.*

import java.time.Instant

final case class SeededUser(email: EmailAddress, displayName: DisplayName, password: String, session: SecretToken)

/** Test fixtures for the browser tests. The caller decides whether seeding is allowed at all. */
trait E2eSeed[F[_]] {

  /** None, with nothing written, when the database already has any user (deleted ones included). */
  def seed(users: List[(EmailAddress, DisplayName)]): F[Option[List[SeededUser]]]
}

object E2eSeed {
  def database[F[_]: Async](xa: Transactor[F], hasher: PasswordHasher[F], now: F[Instant]): E2eSeed[F] =
    new E2eSeed[F] {
      override def seed(users: List[(EmailAddress, DisplayName)]): F[Option[List[SeededUser]]] =
        for {
          prepared <- users.traverse { case (email, name) =>
            for {
              password <- SecretTokens.generate[F]
              session <- SecretTokens.generate[F]
              newPassword <- Async[F].fromEither(
                NewPassword.from(password.value).leftMap(e => new IllegalStateException(e.message))
              )
              hash <- hasher.hash(newPassword)
            } yield (SeededUser(email, name, password.value, session), hash)
          }
          at <- now
          result <- insertAll(prepared, at).transact(xa)
        } yield result
    }

  private def insertAll(
      prepared: List[(SeededUser, PasswordHash)],
      at: Instant
  ): ConnectionIO[Option[List[SeededUser]]] =
    // Two parallel seeds would both see an empty table; this makes the second wait and then refuse.
    sql"LOCK TABLE app_user IN SHARE ROW EXCLUSIVE MODE".update.run *>
      sql"SELECT EXISTS (SELECT 1 FROM app_user)".query[Boolean].unique.flatMap {
        case true  => none[List[SeededUser]].pure[ConnectionIO]
        case false =>
          prepared
            .traverse { case (user, hash) =>
              for {
                id <- AccountSql
                  .insertUser(user.email.value, user.displayName.value, hash.value, Terms.CurrentVersion, at)
                  .withUniqueGeneratedKeys[Long]("id")
                _ <- AccountSql
                  .insertSession(user.session.hash.unsafeArray, id, at, at.plus(AccountPolicy.SessionIdleTimeout))
                  .run
              } yield user
            }
            .map(_.some)
      }
}
