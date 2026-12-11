package genomebrowser.api.handlers

import cats.Monad
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.accounts.AccountsMapping
import genomebrowser.api.auth.SessionCookies
import genomebrowser.api.generated.accounts.AccountsHandler
import genomebrowser.api.generated.accounts.AccountsResource.{
  AuthError,
  ChangePasswordResponse,
  DeleteMeResponse,
  GetMeResponse,
  GetSessionResponse,
  LogInResponse,
  LogOutResponse,
  ResetPasswordResponse,
  SignUpResponse
}
import genomebrowser.api.generated.definitions.{
  ChangePasswordRequest,
  DeleteAccountRequest,
  ErrorCode,
  LoginRequest,
  PasswordResetRequest,
  Session,
  SignUpRequest
}
import genomebrowser.db.accounts.{
  AccountService,
  ChangePasswordResult,
  DeleteAccountResult,
  LoginResult,
  ResetPasswordResult,
  SessionService,
  SignUpResult
}
import genomebrowser.domain.accounts.{AccountError, AuthenticatedUser, NewAccount, NewPassword, SecretToken}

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

  override def changePassword(respond: ChangePasswordResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      body: ChangePasswordRequest
  ): F[ChangePasswordResponse] =
    authContext match {
      case Left(_) =>
        (respond.Unauthorized(
          ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in")
        ): ChangePasswordResponse)
          .pure[F]
      case Right(au) =>
        NewPassword.from(body.newPassword) match {
          case Left(error) =>
            (respond.BadRequest(
              ApiErrors.body(ErrorCode.members.InvalidRequest, error.message)
            ): ChangePasswordResponse)
              .pure[F]
          case Right(next) =>
            accounts.changePassword(au, body.currentPassword, next).map {
              case ChangePasswordResult.Changed     => respond.NoContent
              case ChangePasswordResult.NotSignedIn =>
                respond.Unauthorized(ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in"))
              case ChangePasswordResult.WrongPassword =>
                respond.Forbidden(ApiErrors.body(ErrorCode.members.Forbidden, "Current password is incorrect"))
              case ChangePasswordResult.RateLimited(retryAfter) =>
                respond.TooManyRequests(
                  ApiErrors.body(ErrorCode.members.RateLimited, "Too many failed sign-in attempts; try again later"),
                  retryAfter.toString
                )
            }
        }
    }

  override def deleteMe(respond: DeleteMeResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      body: DeleteAccountRequest
  ): F[DeleteMeResponse] =
    authContext match {
      case Left(_) =>
        (respond.Unauthorized(ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in")): DeleteMeResponse)
          .pure[F]
      case Right(au) =>
        accounts.deleteAccount(au, body.password).map {
          case DeleteAccountResult.Deleted     => respond.NoContent(cookies.clear)
          case DeleteAccountResult.NotSignedIn =>
            respond.Unauthorized(ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in"))
          case DeleteAccountResult.WrongPassword =>
            respond.Forbidden(ApiErrors.body(ErrorCode.members.Forbidden, "Current password is incorrect"))
          case DeleteAccountResult.RateLimited(retryAfter) =>
            respond.TooManyRequests(
              ApiErrors.body(ErrorCode.members.RateLimited, "Too many failed sign-in attempts; try again later"),
              retryAfter.toString
            )
        }
    }

  override def resetPassword(
      respond: ResetPasswordResponse.type
  )(body: PasswordResetRequest): F[ResetPasswordResponse] = {
    val invalidToken = ApiErrors.body(ErrorCode.members.InvalidRequest, "This reset link is invalid or has expired")
    SecretToken.from(body.resetToken) match {
      case Left(_)      => (respond.BadRequest(invalidToken): ResetPasswordResponse).pure[F]
      case Right(token) =>
        NewPassword.from(body.newPassword) match {
          case Left(error) =>
            (respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, error.message)): ResetPasswordResponse)
              .pure[F]
          case Right(next) =>
            accounts.resetPassword(token, next).map {
              case ResetPasswordResult.Reset        => respond.NoContent
              case ResetPasswordResult.InvalidToken => respond.BadRequest(invalidToken)
            }
        }
    }
  }

  override def logOut(respond: LogOutResponse.type)(
      authContext: Either[AuthError.Forbidden.type, Option[AuthenticatedUser]]
  ): F[LogOutResponse] =
    authContext.toOption.flatten.traverse_(au => sessions.end(au.session)).as(respond.NoContent(cookies.clear))

  override def getSession(respond: GetSessionResponse.type)(
      authContext: Either[AuthError.Forbidden.type, Option[AuthenticatedUser]]
  ): F[GetSessionResponse] =
    (respond.Ok(
      Session(user = authContext.toOption.flatten.map(au => AccountsMapping.me(au.user)))
    ): GetSessionResponse)
      .pure[F]

  override def getMe(respond: GetMeResponse.type)(authContext: Either[AuthError, AuthenticatedUser]): F[GetMeResponse] =
    ((authContext match {
      case Right(au) => respond.Ok(AccountsMapping.me(au.user))
      case Left(_)   => respond.Unauthorized(ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in"))
    }): GetMeResponse).pure[F]
}
