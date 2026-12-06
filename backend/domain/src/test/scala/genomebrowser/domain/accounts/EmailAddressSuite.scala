package genomebrowser.domain.accounts

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Arbitrary, Gen}

class EmailAddressSuite extends ScalaCheckSuite {

  private def ok(raw: String): String =
    EmailAddress.from(raw).fold(e => fail(s"expected valid: ${e.message}"), _.value)

  test("trims and lowercases") {
    assertEquals(ok("  Researcher@Example.ORG \n"), "researcher@example.org")
  }

  test("accepts printable ASCII specials") {
    assertEquals(ok("x[y]{}~^_`|\\@z.org"), "x[y]{}~^_`|\\@z.org")
    assertEquals(ok("a+b!#$%&'*-/=?@z"), "a+b!#$%&'*-/=?@z")
  }

  test("length bounds: 3 ok, 2 rejected, 254 ok, 255 rejected") {
    assertEquals(ok("a@b"), "a@b")
    assertEquals(EmailAddress.from("@b"), Left(AccountError.InvalidEmail))
    val at254 = "a" * 126 + "@" + "b" * 127
    assertEquals(at254.length, 254)
    assertEquals(ok(at254), at254)
    assertEquals(EmailAddress.from("a" + at254), Left(AccountError.InvalidEmail))
  }

  test("rejects invalid shapes") {
    for (
      bad <- List("", "abc", "a@@b", "a@b@c", "a b@c", "a@b c", "@b", "a@", "é@b.org", "a@b.org\u0000", "a @b", "a@日本")
    )
      assertEquals(EmailAddress.from(bad), Left(AccountError.InvalidEmail), s"for '$bad'")
  }

  test("interior newline and tab rejected") {
    assertEquals(EmailAddress.from("a\n@b"), Left(AccountError.InvalidEmail))
    assertEquals(EmailAddress.from("a\t@b"), Left(AccountError.InvalidEmail))
  }

  test("key is strip + lowercase and does not validate") {
    assertEquals(EmailAddress.key(" A B "), "a b")
  }

  test("Turkish dotted capital I lowercases with Locale.ROOT") {
    assertEquals(EmailAddress.key("I@X"), "i@x")
  }

  private val anyString: Gen[String] = Gen.oneOf(
    Gen.alphaNumStr,
    Gen
      .listOf(Gen.oneOf(Gen.choose(' ', '~'), Gen.choose('\u0000', 'ÿ'), Gen.const('@'), Gen.const('İ')))
      .map(_.mkString),
    Gen.listOf(Gen.oneOf(Gen.alphaLowerChar, Gen.const('@'), Gen.const('.'), Gen.const(' '))).map(_.mkString)
  )

  property("from output matches Pattern and is idempotent") {
    forAll(anyString) { s =>
      EmailAddress.from(s) match {
        case Right(e) =>
          EmailAddress.Pattern.matches(e.value) && EmailAddress.from(e.value) == Right(e) && e.value.length <= 254
        case Left(_) => true
      }
    }
  }

  property("every valid-shaped lowercase address is accepted unchanged") {
    val local = Gen.nonEmptyListOf(Gen.choose('!', '?')).map(_.mkString)
    forAll(local, local) { (l, d) =>
      val s = s"$l@$d"
      s.length > 254 || EmailAddress.from(s).map(_.value) == Right(s)
    }
  }

  property("strings with no or several @ are rejected") {
    forAll(Gen.listOf(Gen.choose('a', 'z')).map(_.mkString)) { s =>
      EmailAddress.from(s).isLeft && EmailAddress.from(s"$s@$s@$s").isLeft
    }
  }

  property("never accepts non-ASCII after normalisation") {
    implicit val arb: Arbitrary[String] = Arbitrary(Gen.asciiStr.flatMap(a => Gen.const(a + "é")))
    forAll((s: String) => EmailAddress.from(s).isLeft)
  }
}
