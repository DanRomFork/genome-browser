package genomebrowser.domain.annotation

sealed abstract class Strand

object Strand {
  case object Plus extends Strand
  case object Minus extends Strand
  case object Unstranded extends Strand

  /** GFF3 column 7: `+`, `-`, `.` (not stranded) or `?` (unknown). */
  def fromGff(column7: String): Option[Strand] = column7 match {
    case "+"       => Some(Plus)
    case "-"       => Some(Minus)
    case "." | "?" => Some(Unstranded)
    case _         => None
  }
}
