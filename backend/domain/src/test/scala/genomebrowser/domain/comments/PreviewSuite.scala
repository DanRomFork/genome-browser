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
