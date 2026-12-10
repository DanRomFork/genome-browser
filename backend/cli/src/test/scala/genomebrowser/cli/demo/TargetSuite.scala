package genomebrowser.cli.demo

import genomebrowser.cli.demo.DemoTestSupport.*
import genomebrowser.domain.Span
import genomebrowser.domain.annotation.Strand

class TargetSuite extends munit.FunSuite {

  private def span(a: Long, b: Long): Option[Span] = Span.from(a, b).toOption

  private lazy val plus = host("rna-XM_900001.1") // + [200,1400), exons [200,400) [600,800) [1000,1400)
  private lazy val minus = host("rna-XM_900003.1") // - [1100,2300), exons [2100,2300) [1600,1800) [1100,1300)

  test("gene span is the gene's span; transcript span is the transcript's") {
    assertEquals(Target.span(Target.Gene, plus, 5000), span(200, 1400))
    assertEquals(Target.span(Target.Transcript, plus, 5000), span(200, 1400))
    assertEquals(Target.span(Target.Gene, minus, 5000), span(1100, 2300))
  }

  test("exons are numbered from the 5' end on both strands") {
    assertEquals(Target.span(Target.Exon(1), plus, 5000), span(200, 400))
    assertEquals(Target.span(Target.Exon(3), plus, 5000), span(1000, 1400))
    assertEquals(Target.span(Target.Exon(1), minus, 5000), span(2100, 2300))
    assertEquals(Target.span(Target.Exon(3), minus, 5000), span(1100, 1300))
  }

  test("introns sit between exons on both strands") {
    assertEquals(Target.span(Target.Intron(1), plus, 5000), span(400, 600))
    assertEquals(Target.span(Target.Intron(2), plus, 5000), span(800, 1000))
    assertEquals(Target.span(Target.Intron(1), minus, 5000), span(1800, 2100))
    assertEquals(Target.span(Target.Intron(2), minus, 5000), span(1300, 1600))
  }

  test("missing exons and introns give None") {
    assertEquals(Target.span(Target.Exon(4), plus, 5000), None)
    assertEquals(Target.span(Target.Exon(0), plus, 5000), None)
    assertEquals(Target.span(Target.Intron(3), plus, 5000), None)
    assertEquals(Target.span(Target.Intron(0), plus, 5000), None)
  }

  test("a base target is the single middle base of the exon") {
    assertEquals(Target.span(Target.Base(2), plus, 5000), span(700, 701))
    assertEquals(Target.span(Target.Base(1), minus, 5000), span(2200, 2201))
    assertEquals(Target.span(Target.Base(9), plus, 5000), None)
  }

  test("upstream is on the left of a plus-strand transcript, clamped at 0") {
    assertEquals(Target.span(Target.Upstream(100, 300), plus, 5000), span(0, 100))
    assertEquals(Target.span(Target.Upstream(10, 50), plus, 5000), span(140, 190))
  }

  test("upstream is on the right of a minus-strand transcript, clamped to the sequence") {
    assertEquals(Target.span(Target.Upstream(100, 300), minus, 5000), span(2400, 2700))
    assertEquals(Target.span(Target.Upstream(100, 300), minus, 2500), span(2400, 2500))
  }

  test("upstream is None when the gap leaves nothing inside the sequence") {
    assertEquals(Target.span(Target.Upstream(300, 300), plus, 5000), None)
    assertEquals(Target.span(Target.Upstream(100, 300), minus, 2400), None)
    assertEquals(Target.span(Target.Upstream(100, 300), minus, 2350), None)
  }

  test("upstream of an unstranded host is None") {
    assertEquals(Target.span(Target.Upstream(10, 10), plus.copy(strand = Strand.Unstranded), 5000), None)
  }

  test("a target that does not fit in the sequence is None") {
    assertEquals(Target.span(Target.Gene, plus, 1000), None)
    assertEquals(Target.span(Target.Exon(3), plus, 1399), None)
  }

  test("claims carry the set, the feature id and the part") {
    val set = tinySet
    assertEquals(Target.claim(Target.Gene, plus, set), Some((set.value, "gene-LOC900001", "gene")))
    assertEquals(Target.claim(Target.Transcript, plus, set), Some((set.value, "rna-XM_900001.1", "transcript")))
    assertEquals(Target.claim(Target.Exon(2), minus, set), Some((set.value, "rna-XM_900003.1", "exon")))
    assertEquals(Target.claim(Target.Intron(1), minus, set), Some((set.value, "rna-XM_900003.1", "intron")))
  }

  test("bases and upstream regions have no claim") {
    assertEquals(Target.claim(Target.Base(1), plus, tinySet), None)
    assertEquals(Target.claim(Target.Upstream(1, 1), plus, tinySet), None)
  }

  test("a top-level host is its own gene") {
    val top = plus.copy(parent = None, gene = None)
    assertEquals(Target.claim(Target.Gene, top, tinySet), Some((tinySet.value, "rna-XM_900001.1", "gene")))
    assertEquals(Target.span(Target.Gene, top, 5000), span(200, 1400))
  }

  test("exonNumber exists for exon, intron and base targets only") {
    assertEquals(Target.exonNumber(Target.Exon(2)), Some(2))
    assertEquals(Target.exonNumber(Target.Intron(3)), Some(3))
    assertEquals(Target.exonNumber(Target.Base(4)), Some(4))
    assertEquals(Target.exonNumber(Target.Gene), None)
    assertEquals(Target.exonNumber(Target.Transcript), None)
    assertEquals(Target.exonNumber(Target.Upstream(1, 1)), None)
  }

  test("a top-level host keeps exon and intron spans but has no transcript span (the server rejects that claim)") {
    val top = plus.copy(parent = None, gene = None)
    assertEquals(Target.span(Target.Exon(1), top, 5000), span(200, 400))
    assertEquals(Target.span(Target.Intron(1), top, 5000), span(400, 600))
    assertEquals(Target.span(Target.Transcript, top, 5000), None)
  }
}
