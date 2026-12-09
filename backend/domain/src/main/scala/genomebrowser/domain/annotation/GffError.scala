package genomebrowser.domain.annotation

/** A malformed data line; `line` is 1-based. */
final case class GffError(line: Long, message: String)
