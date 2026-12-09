package genomebrowser.domain.comments

import genomebrowser.domain.Span
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.annotation.AnnotationTestSupport.*
import genomebrowser.domain.comments.FeatureMismatch.*
import munit.FunSuite

class FeatureResolutionSuite extends FunSuite {

  private val Set1 = "ncbi-refseq-test1"
  private val Chr1 = "NC_000001.1"

  private def claim(id: String, part: String, set: String = Set1): FeatureClaim =
    FeatureClaim.from(set, id, part).fold(e => fail(s"bad claim: $e"), identity)

  private def resolve(
      index: AnnotationIndex,
      id: String,
      part: String,
      sequence: String,
      span: Span
  ): Either[FeatureMismatch, String] =
    FeatureResolution.resolve(index, claim(id, part), seq(sequence), span).map { ctx =>
      assertEquals(ctx.claim, claim(id, part))
      ctx.label
    }

  private def tiny(id: String, part: String, start: Long, end: Long, sequence: String = Chr1) =
    resolve(tinyIndex, id, part, sequence, span(start, end))

  // ---- golden path on the fixture ----

  test("plus exon 2 of XM_900001.1") {
    assertEquals(tiny("rna-XM_900001.1", "exon", 600, 800), Right("exon 2 of transcript XM_900001.1 (gene orxA)"))
  }

  test("minus exon 1 is the rightmost and exon 3 the leftmost") {
    assertEquals(tiny("rna-XM_900003.1", "exon", 2100, 2300), Right("exon 1 of transcript XM_900003.1 (gene orxB)"))
    assertEquals(tiny("rna-XM_900003.1", "exon", 1600, 1800), Right("exon 2 of transcript XM_900003.1 (gene orxB)"))
    assertEquals(tiny("rna-XM_900003.1", "exon", 1100, 1300), Right("exon 3 of transcript XM_900003.1 (gene orxB)"))
  }

  test("minus introns") {
    assertEquals(tiny("rna-XM_900003.1", "intron", 1800, 2100), Right("intron 1 of transcript XM_900003.1 (gene orxB)"))
    assertEquals(tiny("rna-XM_900003.1", "intron", 1300, 1600), Right("intron 2 of transcript XM_900003.1 (gene orxB)"))
  }

  test("plus introns, including the long one of the two-exon transcript") {
    assertEquals(tiny("rna-XM_900001.1", "intron", 400, 600), Right("intron 1 of transcript XM_900001.1 (gene orxA)"))
    assertEquals(tiny("rna-XM_900001.1", "intron", 800, 1000), Right("intron 2 of transcript XM_900001.1 (gene orxA)"))
    assertEquals(tiny("rna-XM_900002.1", "intron", 400, 1000), Right("intron 1 of transcript XM_900002.1 (gene orxA)"))
  }

  test("the same exon span is a different number in the two transcripts") {
    assertEquals(tiny("rna-XM_900002.1", "exon", 1000, 1400), Right("exon 2 of transcript XM_900002.1 (gene orxA)"))
    assertEquals(tiny("rna-XM_900001.1", "exon", 1000, 1400), Right("exon 3 of transcript XM_900001.1 (gene orxA)"))
  }

  test("a single-exon transcript: exon 1 resolves, intron is NoSuchIntron") {
    assertEquals(tiny("rna-XM_900004.1", "exon", 3000, 3600), Right("exon 1 of transcript XM_900004.1 (gene orxC)"))
    assertEquals(
      tiny("rna-XM_900004.1", "intron", 3000, 3600),
      Left(NoSuchIntron("rna-XM_900004.1", span(3000, 3600)))
    )
  }

  test("gene and transcript labels") {
    assertEquals(tiny("gene-LOC900001", "gene", 200, 1400), Right("gene orxA"))
    assertEquals(tiny("gene-LOC900002", "gene", 1100, 2300), Right("gene orxB"))
    assertEquals(tiny("rna-XM_900001.1", "transcript", 200, 1400), Right("transcript XM_900001.1 (gene orxA)"))
    assertEquals(tiny("rna-XM_900002.1", "transcript", 200, 1400), Right("transcript XM_900002.1 (gene orxA)"))
  }

  test("a feature ending at the last base of its sequence on NC_000002.1") {
    assertEquals(
      tiny("rna-XM_900005.1", "exon", 2800, 3000, "NC_000002.1"),
      Right("exon 2 of transcript XM_900005.1 (gene orxD)")
    )
    assertEquals(tiny("gene-LOC900004", "gene", 2000, 3000, "NC_000002.1"), Right("gene orxD"))
  }

  // ---- mismatches ----

  test("unknown feature, for every part") {
    FeaturePart.all.foreach { p =>
      assertEquals(
        tiny("rna-XM_1.1", p.value, 200, 400),
        Left(UnknownFeature("rna-XM_1.1", claim("x", "gene").annotationSet)),
        p.value
      )
    }
    assertEquals(
      UnknownFeature("rna-XM_1.1", claim("x", "gene").annotationSet).message,
      s"No feature rna-XM_1.1 in annotation set $Set1"
    )
  }

  test("an exon id or a region id is not a feature") {
    assertEquals(tiny("exon-XM_900001.1-1", "exon", 200, 400).left.map(_.getClass), Left(classOf[UnknownFeature]))
    assertEquals(tiny(s"$Chr1:1..5000", "gene", 0, 5000).left.map(_.getClass), Left(classOf[UnknownFeature]))
  }

  test("a gene id with part transcript, exon or intron is NotATranscript") {
    List("transcript", "exon", "intron").foreach { p =>
      assertEquals(tiny("gene-LOC900001", p, 200, 1400), Left(NotATranscript("gene-LOC900001")), p)
    }
    assertEquals(
      NotATranscript("gene-LOC900001").message,
      "Feature gene-LOC900001 has no exons, so it is not a transcript"
    )
  }

  test("a transcript id with part gene is NotAGene") {
    assertEquals(tiny("rna-XM_900001.1", "gene", 200, 1400), Left(NotAGene("rna-XM_900001.1")))
    assertEquals(
      NotAGene("rna-XM_900001.1").message,
      "Feature rna-XM_900001.1 is not a top-level feature, so it is not a gene"
    )
  }

  test("a top-level exon host with part transcript is TopLevelHost") {
    val index = build(
      gff("s", "pseudogene", 1, 100, "+", "ID=ps;Name=P"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=ps")
    )
    assertEquals(resolve(index, "ps", "transcript", "s", span(0, 100)), Left(TopLevelHost("ps")))
    assertEquals(TopLevelHost("ps").message, "Feature ps is a top-level feature; use part gene")
  }

  test("a top-level pseudogene with exons takes gene, exon and intron") {
    val index = build(
      gff("s", "pseudogene", 1, 100, "+", "ID=ps;Name=P;gene=P"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=ps"),
      gff("s", "exon", 51, 60, "+", "ID=e2;Parent=ps")
    )
    assertEquals(resolve(index, "ps", "gene", "s", span(0, 100)), Right("gene P"))
    assertEquals(resolve(index, "ps", "exon", "s", span(50, 60)), Right("exon 2 of gene P"))
    assertEquals(resolve(index, "ps", "intron", "s", span(10, 50)), Right("intron 1 of gene P"))
  }

  test("a parentless tRNA with exons uses the gene phrase and a one-exon numbering") {
    val index = build(
      gff("MT", "tRNA", 1, 70, "-", "ID=rna-trnF;Name=tRNA-Phe;gene=trnF"),
      gff("MT", "exon", 1, 70, "-", "ID=exon-trnF-1;Parent=rna-trnF")
    )
    assertEquals(resolve(index, "rna-trnF", "exon", "MT", span(0, 70)), Right("exon 1 of gene trnF"))
    assertEquals(resolve(index, "rna-trnF", "gene", "MT", span(0, 70)), Right("gene trnF"))
    assertEquals(resolve(index, "rna-trnF", "intron", "MT", span(0, 70)), Left(NoSuchIntron("rna-trnF", span(0, 70))))
  }

  test("a top-level host's phrase uses the gene name, as in the design (gene attribute over transcript_id)") {
    // Design 1: "{G} = the host's top-level ancestor, using its gene attribute, else Name, else ID";
    // for a top-level host the ancestor is the host itself.
    val index = build(
      gff("s", "pseudogene", 1, 100, "+", "ID=ps;Name=N;gene=G;transcript_id=TID"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=ps")
    )
    assertEquals(resolve(index, "ps", "exon", "s", span(0, 10)), Right("exon 1 of gene G"))
  }

  test("a transcript whose ancestor is missing has no gene suffix") {
    val index = build(
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=gone;Name=TT;transcript_id=TT"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=t"),
      gff("s", "exon", 51, 60, "+", "ID=e2;Parent=t")
    )
    assertEquals(resolve(index, "t", "transcript", "s", span(0, 100)), Right("transcript TT"))
    assertEquals(resolve(index, "t", "exon", "s", span(50, 60)), Right("exon 2 of transcript TT"))
    assertEquals(resolve(index, "t", "intron", "s", span(10, 50)), Right("intron 1 of transcript TT"))
  }

  test("a transcript two levels below the gene names the top-level gene") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g;gene=G"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g"),
      gff("s", "primary_transcript", 1, 100, "+", "ID=pt;Parent=t;Name=PT"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=pt")
    )
    assertEquals(resolve(index, "pt", "exon", "s", span(0, 10)), Right("exon 1 of transcript PT (gene G)"))
  }

  test("other sequence, for every part") {
    List("transcript", "exon", "intron").foreach { p =>
      assertEquals(
        tiny("rna-XM_900005.1", p, 2000, 3000),
        Left(OtherSequence("rna-XM_900005.1", seq("NC_000002.1"), seq(Chr1))),
        p
      )
    }
    assertEquals(
      tiny("gene-LOC900004", "gene", 2000, 3000),
      Left(OtherSequence("gene-LOC900004", seq("NC_000002.1"), seq(Chr1)))
    )
    assertEquals(
      OtherSequence("rna-XM_900005.1", seq("NC_000002.1"), seq(Chr1)).message,
      "Feature rna-XM_900005.1 is on NC_000002.1, not NC_000001.1"
    )
  }

  test("gene span off by one at either end") {
    assertEquals(
      tiny("gene-LOC900002", "gene", 1100, 2299),
      Left(SpanMismatch("Gene", "gene-LOC900002", span(1100, 2300), span(1100, 2299)))
    )
    assertEquals(
      tiny("gene-LOC900002", "gene", 1101, 2300),
      Left(SpanMismatch("Gene", "gene-LOC900002", span(1100, 2300), span(1101, 2300)))
    )
    assertEquals(
      SpanMismatch("Gene", "gene-LOC900002", span(1100, 2300), span(1100, 2299)).message,
      "Gene gene-LOC900002 spans start=1100 end=2300, not start=1100 end=2299"
    )
  }

  test("transcript span off by one at either end") {
    assertEquals(
      tiny("rna-XM_900001.1", "transcript", 199, 1400),
      Left(SpanMismatch("Transcript", "rna-XM_900001.1", span(200, 1400), span(199, 1400)))
    )
    assertEquals(
      tiny("rna-XM_900001.1", "transcript", 200, 1401),
      Left(SpanMismatch("Transcript", "rna-XM_900001.1", span(200, 1400), span(200, 1401)))
    )
  }

  test("exon span off by one at either end, or an exon of another transcript") {
    assertEquals(
      tiny("rna-XM_900003.1", "exon", 2101, 2300),
      Left(NoSuchExon("rna-XM_900003.1", span(2101, 2300)))
    )
    assertEquals(
      tiny("rna-XM_900003.1", "exon", 2100, 2299),
      Left(NoSuchExon("rna-XM_900003.1", span(2100, 2299)))
    )
    // XM_900001.1 has [600,800) but XM_900002.1 does not.
    assertEquals(
      tiny("rna-XM_900002.1", "exon", 600, 800),
      Left(NoSuchExon("rna-XM_900002.1", span(600, 800)))
    )
    assertEquals(
      NoSuchExon("rna-XM_900003.1", span(2101, 2300)).message,
      "No exon of rna-XM_900003.1 has start=2101 end=2300"
    )
  }

  test("intron span off by one at either end, or an exon span claimed as an intron") {
    assertEquals(tiny("rna-XM_900003.1", "intron", 1800, 2099).left.map(_.getClass), Left(classOf[NoSuchIntron]))
    assertEquals(tiny("rna-XM_900003.1", "intron", 1801, 2100).left.map(_.getClass), Left(classOf[NoSuchIntron]))
    assertEquals(
      tiny("rna-XM_900003.1", "intron", 2100, 2300),
      Left(NoSuchIntron("rna-XM_900003.1", span(2100, 2300)))
    )
    assertEquals(
      NoSuchIntron("rna-XM_900003.1", span(1800, 2099)).message,
      "rna-XM_900003.1 has no intron with start=1800 end=2099"
    )
  }

  test("an exon claimed as an intron and an intron claimed as an exon are mismatches") {
    assertEquals(tiny("rna-XM_900001.1", "exon", 400, 600).left.map(_.getClass), Left(classOf[NoSuchExon]))
    assertEquals(tiny("rna-XM_900001.1", "intron", 200, 400).left.map(_.getClass), Left(classOf[NoSuchIntron]))
  }

  test("an unstranded host: exon and intron give NoStrand, transcript and gene still work") {
    val index = build(
      gff("s", "gene", 1, 100, ".", "ID=g;gene=G"),
      gff("s", "ncRNA", 1, 100, ".", "ID=t;Parent=g;transcript_id=T"),
      gff("s", "exon", 1, 10, ".", "ID=e1;Parent=t"),
      gff("s", "exon", 51, 60, ".", "ID=e2;Parent=t")
    )
    assertEquals(resolve(index, "t", "exon", "s", span(0, 10)), Left(NoStrand("t")))
    assertEquals(resolve(index, "t", "intron", "s", span(10, 50)), Left(NoStrand("t")))
    assertEquals(resolve(index, "t", "transcript", "s", span(0, 100)), Right("transcript T (gene G)"))
    assertEquals(resolve(index, "g", "gene", "s", span(0, 100)), Right("gene G"))
    assertEquals(NoStrand("t").message, "t has no strand, so its exons are not numbered")
  }

  test("an unstranded host with '?' behaves the same") {
    val index = build(
      gff("s", "mRNA", 1, 100, "?", "ID=t;Parent=g"),
      gff("s", "exon", 1, 10, "?", "ID=e1;Parent=t")
    )
    assertEquals(resolve(index, "t", "exon", "s", span(0, 10)), Left(NoStrand("t")))
  }

  // ---- check order ----

  test("order: unknown feature, then role, then sequence, then span") {
    // role before sequence/span for a gene id with part transcript, even on the wrong sequence and span
    assertEquals(
      tiny("gene-LOC900004", "transcript", 5, 6),
      Left(NotATranscript("gene-LOC900004"))
    )
    assertEquals(tiny("rna-XM_900005.1", "gene", 5, 6), Left(NotAGene("rna-XM_900005.1")))
  }

  test("order: sequence is checked before span") {
    assertEquals(
      tiny("rna-XM_900005.1", "exon", 0, 1).left.map(_.getClass),
      Left(classOf[OtherSequence])
    )
    assertEquals(tiny("gene-LOC900004", "gene", 0, 1).left.map(_.getClass), Left(classOf[OtherSequence]))
  }

  test("order: sequence is checked before the top-level-host rule and before NoStrand") {
    val index = build(
      gff("s", "pseudogene", 1, 100, ".", "ID=ps"),
      gff("s", "exon", 1, 10, ".", "ID=e;Parent=ps")
    )
    assertEquals(
      resolve(index, "ps", "transcript", "other", span(0, 10)).left.map(_.getClass),
      Left(classOf[OtherSequence])
    )
    assertEquals(resolve(index, "ps", "exon", "other", span(0, 10)).left.map(_.getClass), Left(classOf[OtherSequence]))
    assertEquals(resolve(index, "ps", "exon", "s", span(0, 10)), Left(NoStrand("ps")))
  }

  test("order: the top-level-host rule comes before the span check") {
    val index = build(
      gff("s", "pseudogene", 1, 100, "+", "ID=ps"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=ps")
    )
    assertEquals(resolve(index, "ps", "transcript", "s", span(0, 5)), Left(TopLevelHost("ps")))
  }

  test("order: NoStrand comes before the span lookup") {
    val index = build(
      gff("s", "mRNA", 1, 100, ".", "ID=t;Parent=g"),
      gff("s", "exon", 1, 10, ".", "ID=e;Parent=t")
    )
    assertEquals(resolve(index, "t", "intron", "s", span(40, 41)), Left(NoStrand("t")))
  }

  // ---- touching exons ----

  test("touching exons: no intron claim resolves between them, later introns keep their numbers") {
    val index = build(transcriptLines("s", "+", List(span(100, 200), span(200, 300), span(400, 500)))*)
    assertEquals(resolve(index, "rna-T", "intron", "s", span(300, 400)), Right("intron 2 of transcript T (gene G)"))
    assertEquals(
      resolve(index, "rna-T", "intron", "s", span(200, 200 + 1)).left.map(_.getClass),
      Left(classOf[NoSuchIntron])
    )
    assertEquals(resolve(index, "rna-T", "exon", "s", span(200, 300)), Right("exon 2 of transcript T (gene G)"))
  }

  // ---- messages never contain the label of a mismatch ----

  test("every mismatch message is non-empty and names the feature") {
    val all = List(
      UnknownFeature("f", claim("x", "gene").annotationSet),
      NotAGene("f"),
      NotATranscript("f"),
      TopLevelHost("f"),
      OtherSequence("f", seq("a"), seq("b")),
      SpanMismatch("Gene", "f", span(0, 1), span(0, 2)),
      NoSuchExon("f", span(0, 1)),
      NoSuchIntron("f", span(0, 1)),
      NoStrand("f")
    )
    all.foreach(m => assert(m.message.contains("f"), m.message))
  }

  // ---- label rules through the resolution ----

  test("a control character in a name becomes a space, runs collapse") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g;gene=ab%0Acd%09%09ef"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g;Name=T"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=t")
    )
    assertEquals(resolve(index, "g", "gene", "s", span(0, 100)), Right("gene ab cd ef"))
    assertEquals(resolve(index, "t", "exon", "s", span(0, 10)), Right("exon 1 of transcript T (gene ab cd ef)"))
  }

  test("a 300-character name gives a label of 200 code points ending in an ellipsis") {
    val long = "N" * 300
    val index = build(
      gff("s", "gene", 1, 100, "+", s"ID=g;gene=$long"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g;Name=T"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=t")
    )
    val label = resolve(index, "t", "exon", "s", span(0, 10)).fold(m => fail(m.message), identity)
    assertEquals(label.codePointCount(0, label.length), 200)
    assert(label.endsWith("…"))
    assert(label.startsWith("exon 1 of transcript T (gene NNN"))
    val geneLabel = resolve(index, "g", "gene", "s", span(0, 100)).fold(m => fail(m.message), identity)
    assertEquals(geneLabel, "gene " + "N" * 194 + "…")
  }

  test("format characters in a name become spaces end to end") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g;gene=ab%E2%80%AEcd%E2%80%8B%EF%BB%BFef"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g;Name=T"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=t")
    )
    assertEquals(resolve(index, "g", "gene", "s", span(0, 100)), Right("gene ab cd ef"))
    assertEquals(resolve(index, "t", "exon", "s", span(0, 10)), Right("exon 1 of transcript T (gene ab cd ef)"))
  }
}
