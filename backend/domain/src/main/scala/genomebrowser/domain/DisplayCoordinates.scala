package genomebrowser.domain

/** The only place on the backend where 0-based half-open and 1-based inclusive coordinates are converted, both ways. */
object DisplayCoordinates {

  /** `(start + 1, end)`: first and last base, both inclusive. */
  def oneBased(span: Span): (Long, Long) = (span.start + 1, span.end)

  /** First and last base, both inclusive and 1-based, to a span. */
  def fromOneBased(first: Long, last: Long): Either[SpanError, Span] = Span.from(first - 1, last)

  /** `"<first>–<last>"` with an en dash, or just `"<first>"` for a single base. */
  def format(span: Span): String = {
    val (first, last) = oneBased(span)
    if (first == last) first.toString else s"$first–$last"
  }
}
