package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

class CommentBodySuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private val astral = new String(Character.toChars(0x1f9ec)) // DNA emoji, 2 UTF-16 units

  test("1 and 10,000 code points are accepted; 10,001 is too long") {
    assertEquals(CommentBody.from("a").map(_.value), Right("a"))
    assertEquals(CommentBody.from("a" * 10000).map(_.value), Right("a" * 10000))
    assertEquals(CommentBody.from("a" * 10001), Left(CommentError.BodyTooLong))
  }

  test("astral characters count as one code point") {
    assert(CommentBody.from(astral * 10000).isRight)
    assertEquals((astral * 10000).length, 20000)
    assertEquals(CommentBody.from(astral * 10001), Left(CommentError.BodyTooLong))
  }

  test("empty and whitespace-only bodies are blank") {
    assertEquals(CommentBody.from(""), Left(CommentError.BlankBody))
    assertEquals(CommentBody.from(" \n\t"), Left(CommentError.BlankBody))
    assertEquals(CommentBody.from(" "), Left(CommentError.BlankBody))
    assertEquals(CommentBody.from("\r\n \r\n"), Left(CommentError.BlankBody))
  }

  test("control characters other than tab, LF, CR are rejected") {
    assertEquals(CommentBody.from("a\u0000b"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("a\u0007b"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("a\u007fb"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("a\u0085b"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("a\u001cb"), Left(CommentError.BodyControlCharacter))
  }

  test("unpaired surrogates are rejected, paired ones are fine") {
    assertEquals(CommentBody.from("a\uD800b"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("a\uDC00"), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from("\uD800"), Left(CommentError.BodyControlCharacter))
    assert(CommentBody.from("a" + astral).isRight)
  }

  test("tab, newline, CR, markdown and html are stored as typed") {
    val text = "# Title\r\n\t- item <script>alert(1)</script> *bold*\n"
    assertEquals(CommentBody.from(text).map(_.value), Right(text))
  }

  test("no trimming or normalisation") {
    assertEquals(CommentBody.from("  x  ").map(_.value), Right("  x  "))
    assertEquals(CommentBody.from("é").map(_.value), Right("é"))
  }

  test("error order: too long, then control character, then blank") {
    assertEquals(CommentBody.from("\u0000" * 10001), Left(CommentError.BodyTooLong))
    assertEquals(CommentBody.from(" \u0000 "), Left(CommentError.BodyControlCharacter))
    assertEquals(CommentBody.from(" " * 10001), Left(CommentError.BodyTooLong))
  }

  private val genAllowed: Gen[Int] = Gen.oneOf(
    Gen.choose(0x20, 0x7e),
    Gen.oneOf(0x09, 0x0a, 0x0d),
    Gen.choose(0xa0, 0xd7ff),
    Gen.choose(0xe000, 0x10ffff)
  )

  property("a valid body is stored unchanged") {
    forAll(Gen.choose(0, 300).flatMap(Gen.listOfN(_, genAllowed))) { cps =>
      val s = new String(cps.toArray, 0, cps.size)
      val r = CommentBody.from(s)
      if (s.strip().isEmpty) assertEquals(r, Left(CommentError.BlankBody))
      else assertEquals(r.map(_.value), Right(s))
    }
  }

  property("every code point in a Right body is allowed; any forbidden one gives Left") {
    forAll(Gen.listOfN(40, Gen.choose(0, 0x2fff))) { cps =>
      val s = new String(cps.toArray, 0, cps.size)
      val forbidden =
        cps.exists(cp => (Character.getType(cp) == Character.CONTROL.toInt && cp != 9 && cp != 10 && cp != 13))
      if (forbidden) assertEquals(CommentBody.from(s), Left(CommentError.BodyControlCharacter))
    }
  }
}
