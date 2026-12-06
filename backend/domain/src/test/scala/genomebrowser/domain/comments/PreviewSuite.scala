package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

class PreviewSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private val astral = new String(Character.toChars(0x1f9ec))
  private def body(s: String) = CommentBody.from(s).fold(e => fail(e.message), identity)
  private def cps(s: String) = s.codePointCount(0, s.length)

  test("whitespace runs collapse to one space and the ends are stripped") {
    assertEquals(Preview.of(body("  hello \n\n\t world\r\n ")), "hello world")
    assertEquals(Preview.of(body("a  b")), "a b")
  }

  test("exactly 140 code points are kept") {
    assertEquals(Preview.of(body("a" * 140)), "a" * 140)
  }

  test("141 code points become 139 plus an ellipsis") {
    assertEquals(Preview.of(body("a" * 141)), "a" * 139 + "…")
    assertEquals(Preview.of(body("a" * 5000)), "a" * 139 + "…")
  }

  test("astral characters count as one and are never split") {
    assertEquals(Preview.of(body(astral * 140)), astral * 140)
    assertEquals(Preview.of(body(astral * 141)), astral * 139 + "…")
  }

  test("length is measured after collapsing") {
    assertEquals(Preview.of(body("a" * 100 + "\n\n\n\n\n" + "b" * 39)), "a" * 100 + " " + "b" * 39)
  }

  test("a body that is long only through whitespace is not truncated") {
    assertEquals(Preview.of(body("x" + " " * 500 + "y")), "x y")
  }

  // Markdown (B5.3) ---------------------------------------------------------------------------------------------

  test("Markdown markers are stripped") {
    assertEquals(
      Preview.of(body("Is **exon 3** of *LOC123* real? See [paper](https://doi.org/10.1/x).")),
      "Is exon 3 of LOC123 real? See paper."
    )
    assertEquals(Preview.of(body("# Title\n\n- a\n- b\n\n> q")), "Title a b q")
  }

  test("the cut applies to the stripped text, not the raw text") {
    assertEquals(Preview.of(body("[" + "a" * 140 + "](https://example.org/" + "u" * 300 + ")")), "a" * 140)
    assertEquals(Preview.of(body("**" + "a" * 141 + "**")), "a" * 139 + "…")
    assertEquals(Preview.of(body("*" + astral * 141 + "*")), astral * 139 + "…")
  }

  test("bodies that strip to nothing fall back to the collapsed raw text") {
    assertEquals(Preview.of(body("---")), "---")
    assertEquals(Preview.of(body("![](x.png)")), "![](x.png)")
    assertEquals(Preview.of(body("[]()")), "[]()")
    assertEquals(Preview.of(body("  ---\n***\n___ ")), "--- *** ___")
    assertEquals(Preview.of(body("[ref]: https://x.org")), "[ref]: https://x.org")
  }

  test("raw HTML stays literal") {
    assertEquals(Preview.of(body("<b>x</b>")), "<b>x</b>")
  }

  private val genMd: Gen[String] = Gen.oneOf(
    Gen.oneOf("a", "é", astral, " ", "\n", "\t", "*", "_", "`", "~", "[", "]", "(", ")", "!", "#", ">", "-", "|", "<"),
    Gen.oneOf("&", "\\", "1.", "x_y", "---", "http://a.b", "![](", "[]()", "\n\n", "    ", "- [ ] ", "```\n"),
    Gen.alphaStr
  )

  property("Markdown-heavy valid bodies yield 1 to 140 code points with no newline or tab") {
    forAll(Gen.choose(1, 300).flatMap(Gen.listOfN(_, genMd)).map(_.mkString)) { s =>
      CommentBody.from(s).foreach { b =>
        val p = Preview.of(b)
        val n = cps(p)
        assert(n >= 1 && n <= 140, s"$n for [$s]")
        assert(!p.exists(c => c == '\n' || c == '\t' || c == '\r'))
        assertEquals(p, p.strip())
      }
    }
  }

  private val pathological: List[(String, String)] = List(
    "nested quotes" -> (">" * 10000),
    "nested quotes spaced" -> ("> " * 5000),
    "open brackets" -> ("[" * 10000),
    "open links" -> ("[a](" * 2500),
    "stars" -> ("*" * 10000),
    "star words" -> ("*a" * 5000),
    "underscores" -> ("a_ _" * 2500),
    "backticks" -> ("`" * 10000),
    "backtick runs" -> ("`a``" * 2500),
    "angle" -> ("<a" * 5000),
    "images" -> ("![" * 5000),
    "bullets" -> ("- " * 5000),
    "mixed" -> ("**_~a" * 2000),
    "long table" -> ("|a" * 2500 + "\n" + "|-" * 2500 + "\n" + "|b" * 2500),
    "many table rows" -> ("|a|b|\n|-|-|\n" + "|c|d|\n" * 1500),
    "ampersands" -> ("&" * 10000),
    "flat ordered list, empty items" -> ("1.\n" * 3300),
    "flat ordered list, distinct numbers" -> (1 to 2000).map(i => s"$i. a\n").mkString
  )

  // Warm the JIT so the first timed case cannot flake on a cold JVM.
  locally { assert(Preview.of(body("warm *up* [x](y)\n1. a\n2. b\n> q\n" * 50)).nonEmpty) }

  test("flat ordered list at the cap keeps the first numbers and cuts at 140 code points") {
    val p = Preview.of(body((1 to 2000).map(i => s"$i. a\n").mkString.take(10000)))
    assertEquals(cps(p), 140)
    assert(p.startsWith("1. a 2. a 3. a"), p)
    val q = Preview.of(body(("1.\n" * 3300).take(10000)))
    assert(q.nonEmpty && cps(q) <= 140, q)
    assert(q.startsWith("1."), q)
  }

  pathological.foreach { case (name, input) =>
    test(s"pathological input ($name) finishes within 2 s and yields a valid preview") {
      val b = body(input.take(10000))
      val t0 = System.nanoTime()
      val p = Preview.of(b)
      val ms = (System.nanoTime() - t0) / 1000000
      assert(ms < 2000, s"$ms ms")
      assert(p.nonEmpty && cps(p) <= 140, s"length ${cps(p)}")
    }
  }

  private val genChar: Gen[String] = Gen.oneOf(
    Gen.const("a"),
    Gen.const(" "),
    Gen.const("\n"),
    Gen.const("\t"),
    Gen.const(astral),
    Gen.const("é"),
    Gen.const(" ")
  )

  property("every valid body yields 1 to 140 code points, no edge whitespace and no whitespace pairs") {
    forAll(Gen.choose(1, 400).flatMap(Gen.listOfN(_, genChar)).map(_.mkString)) { s =>
      CommentBody.from(s).foreach { b =>
        val p = Preview.of(b)
        val n = cps(p)
        assert(n >= 1 && n <= 140, s"$n")
        assertEquals(p, p.strip())
        assert(!p.exists(c => c == '\n' || c == '\t' || c == ' '))
        assert(!p.contains("  "))
      }
    }
  }
}
