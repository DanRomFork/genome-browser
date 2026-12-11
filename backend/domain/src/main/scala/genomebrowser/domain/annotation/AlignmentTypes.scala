package genomebrowser.domain.annotation

/** GFF3 alignment (SO match-family) feature types. NCBI RefSeq carries them as parentless rows that share one ID over
  * several lines. They are not genes: the browser hides them (JBrowseConfigBuilder), the gene index skips them, and
  * `deploy/import.sh` drops them from new imports. Keep the awk list in `deploy/import.sh` in step with this one.
  */
object AlignmentTypes {
  val All: List[String] = List(
    "cDNA_match",
    "EST_match",
    "match",
    "match_part",
    "nucleotide_match",
    "protein_match",
    "translated_nucleotide_match",
    "nucleotide_to_protein_match",
    "expressed_sequence_match"
  )

  val Set: scala.collection.immutable.Set[String] = All.toSet
}
