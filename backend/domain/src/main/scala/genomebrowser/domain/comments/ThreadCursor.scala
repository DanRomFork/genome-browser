package genomebrowser.domain.comments

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.{Base64, UUID}
import scala.util.Try

/** The position after the last thread of a page, ordered by activity time then id, both descending. */
final case class ThreadCursor(lastActivityAt: Instant, id: ThreadId) {

  /** base64url without padding of `<epochMicros>:<uuid>`. */
  def encode: String = {
    val micros = lastActivityAt.getEpochSecond * 1000000L + lastActivityAt.getNano / 1000
    Base64.getUrlEncoder.withoutPadding().encodeToString(s"$micros:${id.value}".getBytes(StandardCharsets.UTF_8))
  }
}

object ThreadCursor {
  private val Decoded = """^(-?[0-9]{1,18}):([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$""".r

  def decode(s: String): Option[ThreadCursor] =
    Try(new String(Base64.getUrlDecoder.decode(s), StandardCharsets.UTF_8)).toOption.flatMap {
      case Decoded(micros, uuid) =>
        micros.toLongOption.map { m =>
          ThreadCursor(
            Instant.ofEpochSecond(Math.floorDiv(m, 1000000L), Math.floorMod(m, 1000000L) * 1000L),
            ThreadId(UUID.fromString(uuid))
          )
        }
      case _ => None
    }
}
