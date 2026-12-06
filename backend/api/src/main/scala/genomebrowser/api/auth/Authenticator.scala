package genomebrowser.api.auth

import cats.Monad
import cats.syntax.all.*
import genomebrowser.db.accounts.SessionService
import genomebrowser.domain.accounts.AuthenticatedUser
import org.http4s.Request

final class Authenticator[F[_]: Monad](sessions: SessionService[F]) {
  def authenticate(req: Request[F]): F[Option[AuthenticatedUser]] =
    SessionCookies.read(req).flatTraverse(sessions.authenticate)

  /** Adapts to the auth callback of any generated resource; each resource has its own `AuthSchemes` and `AuthError`. */
  def guardrail[S, E](unauthorized: E): (S, Set[String], Request[F]) => F[Either[E, AuthenticatedUser]] =
    (_, _, req) => authenticate(req).map(_.toRight(unauthorized))
}
