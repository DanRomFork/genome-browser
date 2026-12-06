package genomebrowser.db.accounts

import cats.effect.MonadCancelThrow
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.*

import java.time.Instant

trait SessionService[F[_]] {

  /** The user of a valid, unexpired session of an active user. Extends the session at most once per touch interval. */
  def authenticate(token: SecretToken): F[Option[AuthenticatedUser]]

  def end(session: TokenHash): F[Unit]
}

object SessionService {
  def database[F[_]: MonadCancelThrow](xa: Transactor[F], now: F[Instant]): SessionService[F] =
    new SessionService[F] {
      override def authenticate(token: SecretToken): F[Option[AuthenticatedUser]] = {
        val hash = token.hash
        for {
          at <- now
          found <- AccountSql
            .sessionUser(hash.unsafeArray, at)
            .option
            .flatMap[Option[AuthenticatedUser]] {
              case None      => none[AuthenticatedUser].pure[ConnectionIO]
              case Some(row) =>
                val touch =
                  if (row.lastUsedAt.isAfter(at.minus(AccountPolicy.SessionTouchInterval))) ().pure[ConnectionIO]
                  else
                    AccountSql
                      .touchSession(hash.unsafeArray, at, at.plus(AccountPolicy.SessionIdleTimeout))
                      .run
                      .void
                touch.as(
                  Option(AuthenticatedUser(Accounts.user(row.userId, row.email, row.displayName, row.createdAt), hash))
                )
            }
            .transact(xa)
        } yield found
      }

      override def end(session: TokenHash): F[Unit] =
        AccountSql.deleteSession(session.unsafeArray).run.transact(xa).void
    }
}
