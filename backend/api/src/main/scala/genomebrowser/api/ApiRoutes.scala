package genomebrowser.api

import cats.effect.Async
import cats.syntax.all.*
import genomebrowser.api.auth.Authenticator
import genomebrowser.api.generated.accounts.{AccountsHandler, AccountsResource}
import genomebrowser.api.generated.catalog.{CatalogHandler, CatalogResource}
import genomebrowser.api.generated.comments.{CommentsHandler, CommentsResource}
import genomebrowser.api.generated.health.{HealthHandler, HealthResource}
import genomebrowser.domain.accounts.AuthenticatedUser
import io.circe.Printer
import org.http4s.HttpRoutes

object ApiRoutes {
  final case class Handlers[F[_]](
      health: HealthHandler[F],
      catalog: CatalogHandler[F],
      accounts: AccountsHandler[F, AuthenticatedUser],
      comments: CommentsHandler[F, AuthenticatedUser]
  )

  def apply[F[_]: Async](handlers: Handlers[F], authenticator: Authenticator[F]): HttpRoutes[F] =
    new HealthResource[F]().routes(handlers.health) <+>
      new CatalogResource[F]().routes(handlers.catalog) <+>
      new AccountsResource[F, AuthenticatedUser](authenticator.guardrail(AccountsResource.AuthError.Unauthorized)) {
        // Optional response fields are omitted rather than null: the schemas are closed and not nullable.
        override def defaultPrinter: Printer = Printer.noSpaces.copy(dropNullValues = true)
      }.routes(handlers.accounts) <+>
      new CommentsResource[F, AuthenticatedUser](authenticator.guardrail(CommentsResource.AuthError.Unauthorized)) {
        // Optional response fields are omitted rather than null: the schemas are closed and not nullable.
        override def defaultPrinter: Printer = Printer.noSpaces.copy(dropNullValues = true)
      }.routes(handlers.comments)
}
