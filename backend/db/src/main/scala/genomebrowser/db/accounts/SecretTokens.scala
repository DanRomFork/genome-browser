package genomebrowser.db.accounts

import cats.effect.Sync
import genomebrowser.domain.accounts.SecretToken

import java.security.SecureRandom

object SecretTokens {
  private val random = new SecureRandom()

  def generate[F[_]: Sync]: F[SecretToken] = Sync[F].delay {
    val bytes = new Array[Byte](SecretToken.ByteLength)
    random.nextBytes(bytes)
    SecretToken.fromBytes(bytes)
  }
}
