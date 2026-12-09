package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class FeatureLabelSuite extends ScalaCheckSuite {

  private def cps(s: String): Int = s.codePointCount(0, s.length)

  test("plain text is unchanged") {
    assertEquals(
      FeatureLabel.render("exon 1 of transcript XM_1.1 (gene orxA)"),
      "exon 1 of transcript XM_1.1 (gene orxA)"
    )
  }

  test("control characters become spaces") {
    assertEquals(FeatureLabel.render("a\nb\tc\rd\u0000e\u001bf\u007fg\u0085h"), "a b c d e f g h")
  }

  test("line and paragraph separators become spaces") {
    assertEquals(FeatureLabel.render("a b c"), "a b c")
  }

  test("runs of spaces collapse and the ends are trimmed") {
    assertEquals(FeatureLabel.render("  a   b \n\n c  "), "a b c")
  }

  test("other whitespace is kept as is") {
    assertEquals(FeatureLabel.render("a b"), "a b")
  }

  test("exactly 200 code points are kept") {
    val s = "x" * 200
    assertEquals(FeatureLabel.render(s), s)
  }

  test("201 code points are cut to 199 plus an ellipsis") {
    val out = FeatureLabel.render("x" * 201)
    assertEquals(out, "x" * 199 + "…")
    assertEquals(cps(out), 200)
  }

  test("300 characters are cut to 200 ending in an ellipsis") {
    val out = FeatureLabel.render("y" * 300)
    assertEquals(cps(out), 200)
    assert(out.endsWith("…"))
  }

  test("the cut counts code points, not UTF-16 units, and never splits a pair") {
    val s = "😀" * 300
    val out = FeatureLabel.render(s)
    assertEquals(cps(out), 200)
    assertEquals(out, "😀" * 199 + "…")
    assert(!out.exists(Character.isLowSurrogate(_)) || out.codePoints().toArray.forall(c => c != 0xfffd))
  }

  test("200 astral code points are kept whole") {
    val s = "😀" * 200
    assertEquals(FeatureLabel.render(s), s)
  }

  test("control characters are replaced before the length is measured") {
    val out = FeatureLabel.render("a" + "\n" * 500 + "b")
    assertEquals(out, "a b")
  }

  test("an empty or blank input renders as empty") {
    assertEquals(FeatureLabel.render(""), "")
    assertEquals(FeatureLabel.render(" \n\t "), "")
  }

  private val anyText: Gen[String] = Gen
    .listOf(Gen.oneOf(Gen.alphaChar, Gen.const(' '), Gen.const('\n'), Gen.const('\t'), Gen.const(' ')))
    .map(_.mkString)

  property("the output is at most 200 code points, has no control characters and no double spaces") {
    forAll(
      Gen
        .choose(0, 400)
        .flatMap(n =>
          Gen.listOfN(n, Gen.oneOf(Gen.alphaChar, Gen.const(' '), Gen.const('\n'), Gen.const(' '))).map(_.mkString)
        )
    ) { s =>
      val out = FeatureLabel.render(s)
      cps(out) <= 200 && !out.contains("  ") && out.forall(c => !Character.isISOControl(c)) && out == out.strip()
    }
  }

  property("render is idempotent") {
    forAll(anyText) { s =>
      val once = FeatureLabel.render(s)
      FeatureLabel.render(once) == once
    }
  }

  test("Unicode format characters become spaces and collapse like control characters") {
    assertEquals(FeatureLabel.render("a\u202Eb"), "a b")
    assertEquals(FeatureLabel.render("a\u200Bb"), "a b")
    assertEquals(FeatureLabel.render("a\uFEFFb"), "a b")
    assertEquals(FeatureLabel.render("a\u202E\u200B \uFEFF\nb"), "a b")
    assertEquals(FeatureLabel.render("\uFEFFabc\u200B"), "abc")
  }

  test("format characters are replaced before the length is measured") {
    assertEquals(FeatureLabel.render("a" + "\u200B" * 500 + "b"), "a b")
  }
}
