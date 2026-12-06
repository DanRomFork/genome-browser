package genomebrowser.db.accounts

import cats.effect.Async
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import genomebrowser.domain.accounts.{AccountError, AccountPolicy, DisplayName, EmailAddress, UserId}

import java.time.Instant

trait AdminAccounts[F[_]] {
  def createInvite(email: EmailAddress): F[InviteResult]
  def createResetLink(email: EmailAddress): F[ResetLinkResult]
  def listUsers: F[List[UserSummary]]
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

      override def createResetLink(email: EmailAddress): F[ResetLinkResult] =
        for {
          token <- SecretTokens.generate[F]
          at <- now
          expiresAt = at.plus(AccountPolicy.TokenLifetime)
          result <- AccountSql
            .lockActiveUserByEmail(email.value)
            .option
            .flatMap {
              case None       => (ResetLinkResult.NoSuchUser: ResetLinkResult).pure[ConnectionIO]
              case Some(user) =>
                AccountSql.deleteUnusedResets(user.id).run *>
                  AccountSql
                    .insertReset(token.hash.unsafeArray, user.id, at, expiresAt)
                    .run
                    .as(ResetLinkResult.Issued(IssuedToken(token, expiresAt)): ResetLinkResult)
            }
            .transact(xa)
        } yield result

      override def listUsers: F[List[UserSummary]] =
        AccountSql.listUsers
          .to[List]
          .transact(xa)
          .map(_.map { r =>
            UserSummary(
              UserId(r.id),
              r.status,
              r.email.map(stored(_, EmailAddress.from)),
              r.displayName.map(stored(_, DisplayName.from)),
              r.createdAt,
              r.lastSeenAt
            )
          })

      // Stored values that fail domain parsing are corrupt, like in Accounts.user.
      private def stored[A](raw: String, parse: String => Either[AccountError, A]): A =
        parse(raw).fold(e => throw new IllegalStateException(s"Stored user value is invalid: ${e.message}"), identity)
    }
}
