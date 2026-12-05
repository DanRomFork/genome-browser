package genomebrowser.domain.catalog

/** Where imported files live under the data root; shared by import.sh, the CLI and the API. */
object DataLayout {
  val UrlPrefix = "/data"
  val SequenceDir = AnnotationSetId.Reserved

  object SequenceFiles {
    val Fasta = "genomic.fna.gz"
    val Fai = "genomic.fna.gz.fai"
    val Gzi = "genomic.fna.gz.gzi"
    val Aliases = "aliases.txt"
    val AssemblyInfo = "assembly.tsv"
    val AssemblyReport = "assembly_report.txt"
    val All: List[String] = List(Fasta, Fai, Gzi, Aliases, AssemblyInfo, AssemblyReport)
  }

  object AnnotationFiles {
    val Gff = "genes.gff.gz"
    val Tbi = "genes.gff.gz.tbi"
    val TrixIx = "trix/genes.gff.gz.ix"
    val TrixIxx = "trix/genes.gff.gz.ixx"
    val Manifest = "manifest.tsv"
    val All: List[String] = List(Gff, Tbi, TrixIx, TrixIxx, Manifest)
  }

  def sequenceDir(a: Accession): String = s"${a.value}/$SequenceDir"

  def annotationDir(a: Accession, id: AnnotationSetId): String = s"${a.value}/${id.value}"

  def trackId(id: AnnotationSetId): String = s"annotations-${id.value}"
}
