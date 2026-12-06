package genomebrowser.domain.accounts

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import scala.collection.immutable.ArraySeq

/** A bearer secret (session id, invite or reset token): 32 random bytes as 43 base64url characters. */
final case class SecretToken private (value: String) {
  def hash: TokenHash = {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
    new TokenHash(ArraySeq.unsafeWrapArray(digest))
  }

  override def toString: String = "SecretToken(<redacted>)"
}

object SecretToken {
  val ByteLength: Int = 32
  val PatternString: String = "^[A-Za-z0-9_-]{43}$"
  private val Pattern = PatternString.r

  def from(raw: String): Either[AccountError, SecretToken] =
    if (Pattern.matches(raw)) Right(new SecretToken(raw)) else Left(AccountError.InvalidToken)

  def fromBytes(bytes: Array[Byte]): SecretToken = {
    require(bytes.length == ByteLength, s"a secret token needs $ByteLength bytes, got ${bytes.length}")
    new SecretToken(Base64.getUrlEncoder.withoutPadding().encodeToString(bytes))
  }
}

/** The SHA-256 digest of a [[SecretToken]]; the only form that is stored. */
final case class TokenHash private[accounts] (bytes: ArraySeq[Byte]) {
  def unsafeArray: Array[Byte] = bytes.unsafeArray.asInstanceOf[Array[Byte]]
}
