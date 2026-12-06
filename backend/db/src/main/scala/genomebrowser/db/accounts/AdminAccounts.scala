package genomebrowser.db.accounts

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.{AccountPolicy, EmailAddress}

import java.time.Instant

trait AdminAccounts[F[_]] {
  def createInvite(email: EmailAddress): F[InviteResult]
}

object AdminAccounts {
  def database[F[_]: Async](xa: Transactor[F], now: F[Instant]): AdminAccounts[F] =
    new AdminAccounts[F] {
      override def createInvite(email: EmailAddress): F[InviteResult] =
        for {
          token <- SecretTokens.generate[F]
          at <- now
          expiresAt = at.plus(AccountPolicy.TokenLifetime)
          result <- AccountSql
            .emailInUse(email.value)
            .unique
            .flatMap {
              case true  => (InviteResult.EmailInUse: InviteResult).pure[ConnectionIO]
              case false =>
                AccountSql
                  .insertInvite(token.hash.unsafeArray, email.value, at, expiresAt)
                  .run
                  .as(InviteResult.Issued(IssuedToken(token, expiresAt)): InviteResult)
            }
            .transact(xa)
        } yield result
    }
}
