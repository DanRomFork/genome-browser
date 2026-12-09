package genomebrowser.domain.comments

import genomebrowser.domain.annotation.{ExonHost, GeneFeature}

object FeatureLabel {

  /** Control, format (such as bidi overrides and zero-width) and line-separator characters become spaces, runs of
    * spaces collapse, and the result is cut to `CommentPolicy.FeatureLabelMax` code points, ending in `…`.
    */
  def render(raw: String): String = {
    val cps = raw.codePoints().map(cp => if (isSeparatorOrControl(cp)) ' '.toInt else cp).toArray
    val spaced = new String(cps, 0, cps.length)
    val text = spaced.replaceAll(" {2,}", " ").strip()
    val max = CommentPolicy.FeatureLabelMax
    if (text.codePointCount(0, text.length) <= max) text
    else text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…"
  }

  private[comments] def gene(g: GeneFeature): String = render(s"gene ${g.name}")

  private[comments] def transcript(host: ExonHost): String = render(hostPhrase(host))

  private[comments] def exon(n: Int, host: ExonHost): String = render(s"exon $n of ${hostPhrase(host)}")

  private[comments] def intron(n: Int, host: ExonHost): String = render(s"intron $n of ${hostPhrase(host)}")

  private def hostPhrase(host: ExonHost): String =
    if (host.parent.isEmpty) s"gene ${host.gene.map(_.name).getOrElse(host.name)}"
    else
      host.gene match {
        case Some(g) => s"transcript ${host.name} (gene ${g.name})"
        case None    => s"transcript ${host.name}"
      }

  private def isSeparatorOrControl(cp: Int): Boolean = {
    val t = Character.getType(cp)
    t == Character.CONTROL.toInt || t == Character.FORMAT.toInt || t == Character.LINE_SEPARATOR.toInt || t == Character.PARAGRAPH_SEPARATOR.toInt
  }
}
