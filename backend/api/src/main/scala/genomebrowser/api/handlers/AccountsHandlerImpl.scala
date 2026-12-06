package genomebrowser.api.handlers

import cats.Monad
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.accounts.AccountsMapping
import genomebrowser.api.auth.SessionCookies
import genomebrowser.api.generated.accounts.AccountsHandler
import genomebrowser.api.generated.accounts.AccountsResource.{AuthError, GetMeResponse, LogInResponse, LogOutResponse}
import genomebrowser.api.generated.definitions.{ErrorCode, LoginRequest}
import genomebrowser.db.accounts.{AccountService, LoginResult, SessionService}
import genomebrowser.domain.accounts.AuthenticatedUser

final class AccountsHandlerImpl[F[_]: Monad](
    accounts: AccountService[F],
    sessions: SessionService[F],
    cookies: SessionCookies
) extends AccountsHandler[F, AuthenticatedUser] {

  override def logIn(respond: LogInResponse.type)(body: LoginRequest): F[LogInResponse] =
    accounts.logIn(body.email, body.password).map {
      case LoginResult.LoggedIn(user, session) =>
        respond.Ok(AccountsMapping.me(user), cookies.issue(session))
      case LoginResult.InvalidCredentials =>
        respond.Unauthorized(
          ApiErrors.body(ErrorCode.members.Unauthenticated, "Email or password is incorrect")
        )
    }

  override def logOut(respond: LogOutResponse.type)(
      authContext: Either[AuthError.Forbidden.type, Option[AuthenticatedUser]]
  ): F[LogOutResponse] =
    authContext.toOption.flatten.traverse_(au => sessions.end(au.session)).as(respond.NoContent(cookies.clear))

  override def getMe(respond: GetMeResponse.type)(authContext: Either[AuthError, AuthenticatedUser]): F[GetMeResponse] =
    ((authContext match {
      case Right(au) => respond.Ok(AccountsMapping.me(au.user))
      case Left(_)   => respond.Unauthorized(ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in"))
    }): GetMeResponse).pure[F]
}
