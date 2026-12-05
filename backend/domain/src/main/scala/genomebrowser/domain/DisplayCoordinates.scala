package genomebrowser.domain

/** The only place on the backend where 0-based half-open coordinates become 1-based inclusive ones. */
object DisplayCoordinates {

  /** `(start + 1, end)`: first and last base, both inclusive. */
  def oneBased(span: Span): (Long, Long) = (span.start + 1, span.end)

  /** `"<first>–<last>"` with an en dash, or just `"<first>"` for a single base. */
  def format(span: Span): String = {
    val (first, last) = oneBased(span)
    if (first == last) first.toString else s"$first–$last"
  }
}
