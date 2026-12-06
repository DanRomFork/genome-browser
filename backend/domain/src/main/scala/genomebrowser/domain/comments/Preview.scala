package genomebrowser.domain.comments

object Preview {
  private val Whitespace = "[\\p{javaWhitespace}]+".r

  private def collapse(s: String): String = Whitespace.replaceAllIn(s, " ").strip()

  /** Markdown-stripped text (the raw text when nothing is left), whitespace collapsed, cut to `PreviewMax` code points
    * with a trailing ellipsis.
    */
  def of(body: CommentBody): String = {
    val stripped = collapse(MarkdownText.plain(body.value))
    val text = if (stripped.isEmpty) collapse(body.value) else stripped
    if (text.codePointCount(0, text.length) <= CommentPolicy.PreviewMax) text
    else text.substring(0, text.offsetByCodePoints(0, CommentPolicy.PreviewMax - 1)) + "…"
  }
}
