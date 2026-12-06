package genomebrowser.domain.comments

object Preview {
  private val Whitespace = "[\\p{javaWhitespace}]+".r

  /** Whitespace runs collapsed to one space, stripped, and cut to `PreviewMax` code points with a trailing ellipsis. */
  def of(body: CommentBody): String = {
    val text = Whitespace.replaceAllIn(body.value, " ").strip()
    if (text.codePointCount(0, text.length) <= CommentPolicy.PreviewMax) text
    else text.substring(0, text.offsetByCodePoints(0, CommentPolicy.PreviewMax - 1)) + "…"
  }
}
