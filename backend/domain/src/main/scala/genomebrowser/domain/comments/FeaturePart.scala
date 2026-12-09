package genomebrowser.domain.comments

sealed abstract class FeaturePart(val value: String)

object FeaturePart {
  case object Gene extends FeaturePart("gene")
  case object Transcript extends FeaturePart("transcript")
  case object Exon extends FeaturePart("exon")
  case object Intron extends FeaturePart("intron")

  val all: List[FeaturePart] = List(Gene, Transcript, Exon, Intron)

  def from(s: String): Option[FeaturePart] = all.find(_.value == s)
}
