package genomebrowser.domain.accounts

/** A PHC-format Argon2id hash. */
final case class PasswordHash private (value: String) {
  override def toString: String = "PasswordHash(<redacted>)"
}

object PasswordHash {
  val Prefix: String = "$argon2id$"

  def from(s: String): Option[PasswordHash] = if (s.startsWith(Prefix)) Some(new PasswordHash(s)) else None
}
