package genomebrowser.domain.accounts

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class DisplayNameSuite extends ScalaCheckSuite {
  private def ok(raw: String): String = DisplayName.from(raw).fold(e => fail(e.message), _.value)
  private def bad(raw: String): Unit =
    DisplayName.from(raw) match {
      case Left(_: AccountError.InvalidDisplayName) => ()
      case other                                    => fail(s"expected rejection of '$raw', got $other")
    }

  test("plain name") { assertEquals(ok("A. Researcher"), "A. Researcher") }

  test("strips surrounding whitespace") { assertEquals(ok("  Ann  "), "Ann") }

  test("NFC normalises decomposed characters") {
    assertEquals(ok("Café"), "Café")
  }

  test("empty and whitespace-only rejected") {
    bad("")
    bad("   ")
  }

  test("60 code points ok, 61 rejected") {
    assertEquals(ok("a" * 60), "a" * 60)
    bad("a" * 61)
  }

  test("astral characters count as one") {
    val s = "🧬" * 60 // 60 DNA emoji, 120 UTF-16 units
    assertEquals(ok(s), s)
    bad(s + "🧬")
  }

  test("length counted after NFC and strip") {
    assertEquals(ok(" " + "é" * 60 + " "), "é" * 60)
  }

  test("control, line and paragraph separators rejected") {
    bad("a\tb")
    bad("a\nb")
    bad("a\rb")
    bad("a\u0000b")
    bad("a\u007fb")
    bad("a b")
    bad("a b")
    bad("a\u0085b")
  }

  test("reserved name rejected in any case, after strip") {
    bad("Deleted User")
    bad("DELETED USER")
    bad("  deleted user ")
    assertEquals(ok("deleted users"), "deleted users")
    bad("deleted  user".replace("  ", " "))
  }

  test("ordinary spaces and punctuation inside are kept") {
    assertEquals(ok("Dr. Ann-Marie O'Neil"), "Dr. Ann-Marie O'Neil")
  }

  property("accepted names are NFC, stripped, 1..60 code points, no Cc/Zl/Zp") {
    forAll(Gen.listOf(Gen.oneOf(Gen.alphaChar, Gen.const(' '), Gen.const('\n'), Gen.const('́'))).map(_.mkString)) { s =>
      DisplayName.from(s) match {
        case Right(n) =>
          val v = n.value
          val cps = v.codePointCount(0, v.length)
          v == v.strip() && v == java.text.Normalizer.normalize(v, java.text.Normalizer.Form.NFC) &&
          cps >= 1 && cps <= 60 && !v.exists(c => c == '\n')
        case Left(_) => true
      }
    }
  }

  property("idempotent") {
    forAll(Gen.alphaNumStr) { s =>
      DisplayName.from(s).forall(n => DisplayName.from(n.value) == Right(n))
    }
  }
}
