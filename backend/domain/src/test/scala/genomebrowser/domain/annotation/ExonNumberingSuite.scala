package genomebrowser.domain.annotation

import genomebrowser.domain.Span
import genomebrowser.domain.annotation.AnnotationTestSupport.*
import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

import scala.util.Random

class ExonNumberingSuite extends ScalaCheckSuite {

  private def host(lines: List[String], id: String = "rna-T"): ExonHost =
    build(lines*).host(id).getOrElse(fail(s"no host $id"))

  private val a = span(100, 200)
  private val b = span(300, 400)
  private val c = span(500, 600)

  // ---- fivePrimeOrder ----

  test("plus orders ascending, minus descending, unstranded gives None") {
    assertEquals(ExonNumbering.fivePrimeOrder(List(c, a, b), Strand.Plus), Some(Vector(a, b, c)))
    assertEquals(ExonNumbering.fivePrimeOrder(List(c, a, b), Strand.Minus), Some(Vector(c, b, a)))
    assertEquals(ExonNumbering.fivePrimeOrder(List(c, a, b), Strand.Unstranded), None)
  }

  test("empty input orders to empty") {
    assertEquals(ExonNumbering.fivePrimeOrder(Nil, Strand.Plus), Some(Vector.empty[Span]))
  }

  // ---- fixture: NCBI exon ID suffixes equal computed numbers ----

  test("the fixture's exon ID suffixes equal the computed numbers on both strands") {
    val byParent = tinyLines.flatMap(l => Gff3.parseLine(l).toOption.flatten).filter(_.featureType == "exon")
    assert(byParent.nonEmpty)
    byParent.foreach { r =>
      val id = r.attributes("ID") // exon-XM_900003.1-2
      val parent = r.attributes("Parent")
      val suffix = id.substring(id.lastIndexOf('-') + 1).toInt
      val h = tinyIndex.host(parent).getOrElse(fail(s"no host $parent"))
      assertEquals(h.exonNumber(r.span), Some(suffix), id)
      assertEquals(h.exon(suffix), Some(r.span), id)
    }
  }

  test("fixture: minus transcript, exon 1 is the rightmost") {
    val h = tinyIndex.host("rna-XM_900003.1").get
    assertEquals(h.exons, Vector(span(2100, 2300), span(1600, 1800), span(1100, 1300)))
    assertEquals(h.exon(1), Some(span(2100, 2300)))
    assertEquals(h.exon(3), Some(span(1100, 1300)))
    assertEquals(h.intron(1), Some(span(1800, 2100)))
    assertEquals(h.intron(2), Some(span(1300, 1600)))
  }

  test("fixture: plus transcripts") {
    val h1 = tinyIndex.host("rna-XM_900001.1").get
    assertEquals(h1.exons, Vector(span(200, 400), span(600, 800), span(1000, 1400)))
    assertEquals(h1.intron(1), Some(span(400, 600)))
    assertEquals(h1.intron(2), Some(span(800, 1000)))
    val h2 = tinyIndex.host("rna-XM_900002.1").get
    assertEquals(h2.intron(1), Some(span(400, 1000)))
  }

  // ---- ExonHost accessors ----

  test("exon(n) is 1-based and None out of range") {
    val h = host(transcriptLines("s", "+", List(a, b, c)))
    assertEquals(h.exon(0), None)
    assertEquals(h.exon(1), Some(a))
    assertEquals(h.exon(3), Some(c))
    assertEquals(h.exon(4), None)
    assertEquals(h.exon(-1), None)
  }

  test("intron(n) is None for 0, for n >= exon count and negative n") {
    val h = host(transcriptLines("s", "+", List(a, b, c)))
    assertEquals(h.intron(0), None)
    assertEquals(h.intron(1), Some(span(200, 300)))
    assertEquals(h.intron(2), Some(span(400, 500)))
    assertEquals(h.intron(3), None)
    assertEquals(h.intron(-1), None)
  }

  test("minus intron n lies between exon n+1 and exon n and touches both") {
    val h = host(transcriptLines("s", "-", List(a, b, c)))
    assertEquals(h.exons, Vector(c, b, a))
    assertEquals(h.intron(1), Some(span(400, 500)))
    assertEquals(h.intron(2), Some(span(200, 300)))
    List(1, 2).foreach { n =>
      val i = h.intron(n).get
      assertEquals(i.start, h.exon(n + 1).get.end)
      assertEquals(i.end, h.exon(n).get.start)
    }
  }

  test("a single-exon transcript has no introns on either strand") {
    List("+", "-").foreach { strand =>
      val h = host(transcriptLines("s", strand, List(a)))
      assertEquals(h.exon(1), Some(a))
      assertEquals(h.intron(1), None)
      assertEquals(h.intronNumber(span(200, 300)), None)
    }
  }

  test("exonNumber and intronNumber of foreign spans are None") {
    val h = host(transcriptLines("s", "+", List(a, b)))
    assertEquals(h.exonNumber(span(100, 199)), None)
    assertEquals(h.exonNumber(span(200, 300)), None)
    assertEquals(h.intronNumber(span(200, 299)), None)
    assertEquals(h.intronNumber(a), None)
    assertEquals(h.exonNumber(b), Some(2))
    assertEquals(h.intronNumber(span(200, 300)), Some(1))
  }

  test("touching exons give no intron and later intron numbers are kept") {
    // exons [100,200) [200,300) [400,500): exon 1 and 2 touch, so there is no intron 1; the gap is intron 2.
    val x = span(100, 200)
    val y = span(200, 300)
    val z = span(400, 500)
    val plus = host(transcriptLines("s", "+", List(z, y, x)))
    assertEquals(plus.intron(1), None)
    assertEquals(plus.intron(2), Some(span(300, 400)))
    assertEquals(plus.intronNumber(span(300, 400)), Some(2))
    assertEquals(plus.exonNumber(z), Some(3))
    // On minus the order flips: exon 1 [400,500), 2 [200,300), 3 [100,200): intron 1 is the gap, intron 2 absent.
    val minus = host(transcriptLines("s", "-", List(z, y, x)))
    assertEquals(minus.intron(1), Some(span(300, 400)))
    assertEquals(minus.intron(2), None)
    assertEquals(minus.intronNumber(span(300, 400)), Some(1))
  }

  test("unstranded hosts have no numbering") {
    val h = host(transcriptLines("s", ".", List(a, b)))
    assertEquals(h.numbered, false)
    assertEquals(h.exon(1), None)
    assertEquals(h.intron(1), None)
    assertEquals(h.exonNumber(a), None)
    assertEquals(h.intronNumber(span(200, 300)), None)
  }

  test("'?' strand is unnumbered too") {
    assertEquals(host(transcriptLines("s", "?", List(a, b))).numbered, false)
  }

  // ---- properties ----

  /** Non-overlapping exons in a random order; `gap` may be 0 so exons can touch. */
  private def exonSets(minGap: Int): Gen[Vector[Span]] =
    for {
      n <- Gen.choose(1, 8)
      first <- Gen.choose(0L, 100L)
      parts <- Gen.listOfN(n, Gen.zip(Gen.choose(minGap, 50), Gen.choose(1, 50)))
    } yield {
      val spans = parts
        .foldLeft((first, Vector.empty[Span])) { case ((pos, acc), (gap, len)) =>
          val s = pos + gap
          (s + len, acc :+ span(s, s + len))
        }
        ._2
      new Random(spans.hashCode).shuffle(spans)
    }

  private def numbersOf(strand: String, exons: Vector[Span]): Map[Span, Int] = {
    val h = host(transcriptLines("s", strand, exons))
    exons.map(e => e -> h.exonNumber(e).getOrElse(-1)).toMap
  }

  property("numbering is a bijection onto 1..n on either strand, and exon(n) inverts it") {
    forAll(exonSets(0), Gen.oneOf("+", "-")) { (exons, strand) =>
      val nums = numbersOf(strand, exons)
      val h = host(transcriptLines("s", strand, exons))
      nums.values.toList.sorted == (1 to exons.size).toList &&
      nums.forall { case (e, n) => h.exon(n).contains(e) }
    }
  }

  property("flipping the strand reverses the numbering") {
    forAll(exonSets(0)) { exons =>
      val plus = numbersOf("+", exons)
      val minus = numbersOf("-", exons)
      exons.forall(e => minus(e) == exons.size + 1 - plus(e))
    }
  }

  property("plus numbering follows ascending start") {
    forAll(exonSets(0)) { exons =>
      val nums = numbersOf("+", exons)
      exons.sortBy(_.start).zipWithIndex.forall { case (e, i) => nums(e) == i + 1 }
    }
  }

  property("with gaps, every intron n touches exon n and n+1 and there are n-1 of them") {
    forAll(exonSets(1), Gen.oneOf("+", "-")) { (exons, strand) =>
      val h = host(transcriptLines("s", strand, exons))
      val introns = (1 until exons.size).map(h.intron)
      introns.forall(_.isDefined) &&
      h.intron(exons.size).isEmpty &&
      (1 until exons.size).forall { n =>
        val i = h.intron(n).get
        val (e1, e2) = (h.exon(n).get, h.exon(n + 1).get)
        val touches =
          if (strand == "+") i.start == e1.end && i.end == e2.start
          else i.start == e2.end && i.end == e1.start
        touches && h.intronNumber(i).contains(n)
      }
    }
  }

  property("flipping the strand maps intron k to intron n-k of the same span") {
    forAll(exonSets(1)) { exons =>
      val plus = host(transcriptLines("s", "+", exons))
      val minus = host(transcriptLines("s", "-", exons))
      val n = exons.size
      (1 until n).forall(k => plus.intron(k) == minus.intron(n - k))
    }
  }

  property("with touching exons, intron numbers are kept and only touching pairs lack one") {
    forAll(exonSets(0), Gen.oneOf("+", "-")) { (exons, strand) =>
      val h = host(transcriptLines("s", strand, exons))
      (1 until exons.size).forall { n =>
        val touching =
          if (strand == "+") h.exon(n).get.end == h.exon(n + 1).get.start
          else h.exon(n + 1).get.end == h.exon(n).get.start
        h.intron(n).isEmpty == touching
      }
    }
  }

  property("unstranded exons are listed ascending and unnumbered") {
    forAll(exonSets(0)) { exons =>
      val h = host(transcriptLines("s", ".", exons))
      h.exons == exons.sortBy(_.start) && !h.numbered
    }
  }

  test("a duplicated exon row leaves numbering 1..n and intron numbering unchanged, on both strands") {
    List("+", "-").foreach { strand =>
      val once = host(transcriptLines("s", strand, List(a, b, c)))
      val dup = host(transcriptLines("s", strand, List(a, b, b, c, a)))
      assertEquals(dup.exons, once.exons, strand)
      assertEquals(List(a, b, c).map(dup.exonNumber), List(a, b, c).map(once.exonNumber), strand)
      assertEquals(List(1, 2, 3).map(dup.exon), List(1, 2, 3).map(once.exon), strand)
      assertEquals((0 to 3).map(dup.intron), (0 to 3).map(once.intron), strand)
      assertEquals(dup.exon(4), None, strand)
    }
  }

  property("duplicate exon rows never change numbering or introns") {
    forAll(exonSets(0), Gen.oneOf("+", "-")) { (exons, strand) =>
      val once = host(transcriptLines("s", strand, exons))
      val dup = host(transcriptLines("s", strand, exons ++ exons.take(3)))
      dup.exons == once.exons && (0 to exons.size + 1).forall(n => dup.intron(n) == once.intron(n))
    }
  }
}
