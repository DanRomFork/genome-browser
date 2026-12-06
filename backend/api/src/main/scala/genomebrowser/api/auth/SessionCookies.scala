package genomebrowser.api.auth

import genomebrowser.domain.accounts.SecretToken
import org.http4s.{HttpDate, Request, ResponseCookie, SameSite}

final class SessionCookies(secure: Boolean) {
  private def cookie(value: String, maxAge: Long, expires: Option[HttpDate]): String =
    ResponseCookie(
      SessionCookies.Name,
      value,
      expires = expires,
      maxAge = Some(maxAge),
      path = Some(SessionCookies.Path),
      secure = secure,
      httpOnly = true,
      sameSite = Some(SameSite.Lax)
    ).renderString

  def issue(token: SecretToken): String = cookie(token.value, SessionCookies.MaxAgeSeconds, None)

  // Not ResponseCookie.clearCookie: it keeps the original Max-Age, which wins over Expires in browsers.
  def clear: String = cookie("", 0L, Some(HttpDate.Epoch))
}

object SessionCookies {
  val Name = "gb_session"
  val Path = "/api"
  val MaxAgeSeconds = 34560000L

  /** The first `gb_session` cookie whose value is a well-formed token. */
  def read[F[_]](req: Request[F]): Option[SecretToken] =
    req.cookies.filter(_.name == Name).collectFirst(Function.unlift(c => SecretToken.from(c.content).toOption))
}
