package genomebrowser.db.accounts

import cats.effect.Async
import cats.effect.std.Semaphore
import cats.syntax.all.*
import com.password4j.types.Argon2
import com.password4j.{Argon2Function, Password as Psw}
import genomebrowser.domain.accounts.{NewPassword, Password, PasswordHash, PasswordHasher}

final case class Argon2Params(memoryKiB: Int, iterations: Int, parallelism: Int)

object Argon2Params {

  /** The OWASP baseline for Argon2id. */
  val Production: Argon2Params = Argon2Params(19456, 2, 1)

  /** Cheap parameters for tests only. */
  val Fast: Argon2Params = Argon2Params(16, 1, 1)
}

object Argon2PasswordHasher {
  private val SaltBytes = 16
  private val OutputBytes = 32
  private val Version = 19
  private val MaxConcurrentHashes = 4

  /** Hashing runs on the blocking pool behind a semaphore, which caps both heap use and CPU spent on hashing. */
  def create[F[_]: Async](params: Argon2Params): F[PasswordHasher[F]] =
    for {
      cores <- Async[F].delay(Runtime.getRuntime.availableProcessors())
      semaphore <- Semaphore[F](math.min(MaxConcurrentHashes, cores).toLong)
    } yield new PasswordHasher[F] {
      private val function =
        Argon2Function.getInstance(
          params.memoryKiB,
          params.iterations,
          params.parallelism,
          OutputBytes,
          Argon2.ID,
          Version
        )

      def hash(password: NewPassword): F[PasswordHash] =
        limited(Psw.hash(password.password.value).addRandomSalt(SaltBytes).`with`(function).getResult).flatMap { s =>
          PasswordHash.from(s).liftTo[F](new IllegalStateException("password4j did not produce an Argon2id hash"))
        }

      def verify(password: Password, hash: PasswordHash): F[Boolean] =
        limited(Psw.check(password.value, hash.value).`with`(Argon2Function.getInstanceFromHash(hash.value)))

      def needsRehash(hash: PasswordHash): Boolean =
        try {
          val stored = Argon2Function.getInstanceFromHash(hash.value)
          stored.getMemory != params.memoryKiB || stored.getIterations != params.iterations ||
          stored.getParallelism != params.parallelism || stored.getVersion != Version ||
          stored.getOutputLength != OutputBytes
        } catch { case _: RuntimeException => true }

      private def limited[A](work: => A): F[A] = semaphore.permit.surround(Async[F].blocking(work))
    }
}
