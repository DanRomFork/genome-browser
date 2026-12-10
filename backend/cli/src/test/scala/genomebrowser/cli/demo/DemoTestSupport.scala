package genomebrowser.cli.demo

import genomebrowser.domain.annotation.{AnnotationIndex, ExonHost}
import genomebrowser.domain.catalog.*
import genomebrowser.testkit.{AnnotationFixtures, CatalogFixtures}

import java.time.Instant

object DemoTestSupport {

  private def seqName(s: String): SequenceName = SequenceName.from(s).toOption.get

  def assemblyOf(reg: AssemblyRegistration): Assembly =
    Assembly(
      reg.accession,
      reg.name,
      reg.source,
      reg.organism,
      reg.sequences,
      List(
        AnnotationSet(reg.annotationSet.id, reg.annotationSet.source, reg.annotationSet.release, true, Instant.EPOCH)
      )
    )

  val tiny: Assembly = assemblyOf(CatalogFixtures.tiny)
  val tinyIndex: AnnotationIndex = AnnotationFixtures.tinyIndex
  val tinySet: AnnotationSetId = AnnotationFixtures.tinySet

  def host(id: String): ExonHost = tinyIndex.host(id).getOrElse(throw new NoSuchElementException(id))

  /** A plus-strand transcript `xm` of gene `gene` with the given exons (1-based GFF coordinates). */
  private def plusModel(
      seq: String,
      gene: String,
      xm: String,
      product: String,
      strand: String,
      exons: List[(Int, Int)]
  ): List[String] = {
    val lo = exons.map(_._1).min
    val hi = exons.map(_._2).max
    def row(kind: String, s: Int, e: Int, attrs: String) = s"$seq\tt\t$kind\t$s\t$e\t.\t$strand\t.\t$attrs"
    row("gene", lo, hi, s"ID=gene-$gene;Name=$gene;gene=$gene") ::
      row("mRNA", lo, hi, s"ID=rna-$xm;Parent=gene-$gene;Name=$xm;gene=$gene;product=$product") ::
      exons.zipWithIndex.map { case ((s, e), i) =>
        row("exon", s, e, s"ID=exon-$xm-${i + 1};Parent=rna-$xm;gene=$gene")
      }
  }

  /** (gene, transcript, product, strand, exons). */
  def gff(models: (String, String, String, String, List[(Int, Int)])*): AnnotationIndex =
    AnnotationIndex
      .build("##gff-version 3" :: models.toList.flatMap { case (g, x, p, st, ex) =>
        plusModel("SEQ1", g, x, p, st, ex)
      })
      .fold(e => throw new IllegalStateException(e.message), identity)

  def assemblyWith(length: Long): Assembly =
    assemblyOf(
      AssemblyRegistration
        .from(
          Accession.from("GCF_000000009.1").toOption.get,
          "mini",
          "NCBI RefSeq",
          Organism("Mini mini", TaxonId.from(1).toOption.get),
          List(RefSequence(seqName("SEQ1"), length, Nil)),
          NewAnnotationSet(AnnotationSetId.from("set-1").toOption.get, "NCBI RefSeq", "R1")
        )
        .fold(es => throw new IllegalStateException(es.map(_.message).mkString), identity)
    )
}
