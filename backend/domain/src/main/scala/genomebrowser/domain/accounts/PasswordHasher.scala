package genomebrowser.domain.accounts

trait PasswordHasher[F[_]] {
  def hash(password: NewPassword): F[PasswordHash]
  def verify(password: Password, hash: PasswordHash): F[Boolean]

  /** True when the hash was made with parameters other than the current ones. */
  def needsRehash(hash: PasswordHash): Boolean
}
