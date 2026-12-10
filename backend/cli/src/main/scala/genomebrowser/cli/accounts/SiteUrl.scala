package genomebrowser.cli.accounts

import cats.MonadThrow
import cats.effect.std.Env
import genomebrowser.db.EnvVars
import genomebrowser.domain.accounts.SecretToken
import genomebrowser.domain.comments.ThreadId

final case class SiteUrl private (value: String) {
  def inviteLink(token: SecretToken): String = s"$value/signup#invite=${token.value}"
  def resetLink(token: SecretToken): String = s"$value/reset-password#token=${token.value}"
  def threadLink(id: ThreadId): String = s"$value/t/${id.value}"
}

object SiteUrl {
  private val Pattern = "^https?://[^/?#\\s]+$".r

  def from(raw: String): Option[SiteUrl] = Some(raw).filter(Pattern.matches).map(new SiteUrl(_))

  def load[F[_]: Env: MonadThrow]: F[SiteUrl] =
    EnvVars.optional[F, SiteUrl]("SITE_URL", "https://localhost")(from)
}
