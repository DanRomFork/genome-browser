package genomebrowser.domain

/** A non-empty region in 0-based, half-open coordinates: `0 <= start < end`. */
final case class Span private (start: Long, end: Long) {

  def length: Long = end - start

  /** Half-open: spans that merely touch do not overlap. */
  def overlaps(other: Span): Boolean = start < other.end && other.start < end

  def contains(pos: Long): Boolean = start <= pos && pos < end

  def fitsWithin(sequenceLength: Long): Boolean = end <= sequenceLength
}

object Span {

  def from(start: Long, end: Long): Either[SpanError, Span] =
    if (start < 0) Left(SpanError.NegativeStart(start))
    else if (start >= end) Left(SpanError.EmptyOrInverted(start, end))
    else Right(new Span(start, end))

  /** The full validation rule: `0 <= start < end <= sequenceLength`. */
  def within(start: Long, end: Long, sequenceLength: Long): Either[SpanError, Span] =
    if (sequenceLength <= 0) Left(SpanError.InvalidSequenceLength(sequenceLength))
    else
      from(start, end).filterOrElse(
        _.fitsWithin(sequenceLength),
        SpanError.BeyondSequenceEnd(end, sequenceLength)
      )
}
