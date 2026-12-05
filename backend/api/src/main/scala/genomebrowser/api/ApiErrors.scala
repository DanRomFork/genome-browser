package genomebrowser.api

import genomebrowser.api.generated.definitions.{ApiError, ApiErrorDetail, ErrorCode}
import org.http4s.circe.CirceEntityEncoder.*
import org.http4s.{Response, Status}

object ApiErrors {
  def body(code: ErrorCode, message: String): ApiError = ApiError(ApiErrorDetail(code, message))

  def status(code: ErrorCode): Status = code match {
    case ErrorCode.members.InvalidRequest  => Status.BadRequest
    case ErrorCode.members.Unauthenticated => Status.Unauthorized
    case ErrorCode.members.Forbidden       => Status.Forbidden
    case ErrorCode.members.NotFound        => Status.NotFound
    case ErrorCode.members.Conflict        => Status.Conflict
    case ErrorCode.members.Gone            => Status.Gone
    case ErrorCode.members.RateLimited     => Status.TooManyRequests
    case ErrorCode.members.Internal        => Status.InternalServerError
    case ErrorCode.members.Unavailable     => Status.ServiceUnavailable
  }

  def response[F[_]](code: ErrorCode, message: String): Response[F] =
    Response[F](status(code)).withEntity(body(code, message))
}
