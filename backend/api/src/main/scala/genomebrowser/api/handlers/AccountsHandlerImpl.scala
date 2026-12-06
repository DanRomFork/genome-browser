package genomebrowser.api.handlers

import cats.Monad
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.accounts.AccountsMapping
import genomebrowser.api.auth.SessionCookies
import genomebrowser.api.generated.accounts.AccountsHandler
import genomebrowser.api.generated.accounts.AccountsResource.{
  AuthError,
  GetMeResponse,
  LogInResponse,
  LogOutResponse,
  SignUpResponse
}
import genomebrowser.api.generated.definitions.{ErrorCode, LoginRequest, SignUpRequest}
import genomebrowser.db.accounts.{AccountService, LoginResult, SessionService, SignUpResult}
import genomebrowser.domain.accounts.{AccountError, AuthenticatedUser, NewAccount}

final class AccountsHandlerImpl[F[_]: Monad](
    accounts: AccountService[F],
    sessions: SessionService[F],
    cookies: SessionCookies
) extends AccountsHandler[F, AuthenticatedUser] {
  private val InvalidInvite = "This invite link is invalid or has expired"

  override def signUp(respond: SignUpResponse.type)(body: SignUpRequest): F[SignUpResponse] =
    NewAccount.from(body.inviteToken, body.email, body.displayName, body.password, body.acceptTerms) match {
      case Left(errors) =>
        val message =
          if (errors.contains(AccountError.InvalidToken)) InvalidInvite
          else errors.map(_.message).mkString("; ")
        (respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, message)): SignUpResponse).pure[F]
      case Right(account) =>
        accounts.signUp(account).map {
          case SignUpResult.SignedUp(user, session) =>
            respond.Created(AccountsMapping.me(user), cookies.issue(session))
          case SignUpResult.InvalidInvite =>
            respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, InvalidInvite))
          case SignUpResult.EmailMismatch =>
            respond.BadRequest(
              ApiErrors.body(ErrorCode.members.InvalidRequest, "This invite was issued for a different email address")
            )
          case SignUpResult.EmailTaken =>
            respond.Conflict(
              ApiErrors.body(ErrorCode.members.Conflict, "An account with this email address already exists")
            )
        }
    }

  override def logIn(respond: LogInResponse.type)(body: LoginRequest): F[LogInResponse] =
    accounts.logIn(body.email, body.password).map {
      case LoginResult.LoggedIn(user, session) =>
        respond.Ok(AccountsMapping.me(user), cookies.issue(session))
      case LoginResult.InvalidCredentials =>
        respond.Unauthorized(
          ApiErrors.body(ErrorCode.members.Unauthenticated, "Email or password is incorrect")
        )
      case LoginResult.RateLimited(retryAfter) =>
        respond.TooManyRequests(
          ApiErrors.body(ErrorCode.members.RateLimited, "Too many failed sign-in attempts; try again later"),
          retryAfter.toString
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
