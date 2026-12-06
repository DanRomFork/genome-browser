package genomebrowser.domain.accounts

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class PasswordSuite extends ScalaCheckSuite {
  private def np(raw: String) = NewPassword.from(raw)

  test("11 code points too short, 12 ok") {
    assertEquals(np("a" * 11).left.toOption, Some(AccountError.PasswordTooShort))
    assert(np("a" * 12).isRight)
  }

  test("256 ok, 257 too long") {
    assert(np("a" * 256).isRight)
    assertEquals(np("a" * 257).left.toOption, Some(AccountError.PasswordTooLong))
  }

  test("astral characters count as one code point") {
    assert(np("🧬" * 12).isRight)
    assertEquals(np("🧬" * 11).left.toOption, Some(AccountError.PasswordTooShort))
    assert(np("🧬" * 256).isRight)
  }

  test("no composition rules and spaces are kept") {
    assert(np("            ").isRight)
    assert(np("correct horse battery").isRight)
  }

  test("NFKC: fullwidth equals ASCII, length counted after normalisation") {
    val full = "ｐａｓｓｗｏｒｄ１２３４" // 12 fullwidth
    val n = np(full).getOrElse(fail("should be valid"))
    assertEquals(n.password.value, "password1234")
    // ligature expands: "ﬃ" -> "ffi" (1 -> 3 code points)
    assert(np("ﬃ" * 4).isRight) // 12 after NFKC
    assertEquals(np("ﬃ" * 3).left.toOption, Some(AccountError.PasswordTooShort))
  }

  test("empty password too short") { assertEquals(np("").left.toOption, Some(AccountError.PasswordTooShort)) }

  test("attempt: 1024 ok, 1025 None, and any content allowed") {
    assert(Password.attempt("a" * 1024).isDefined)
    assert(Password.attempt("a" * 1025).isEmpty)
    assert(Password.attempt("").isDefined)
    assert(Password.attempt("x").isDefined)
  }

  test("attempt rejects when raw is long even if NFKC would shrink it") {
    // raw length counts UTF-16 units before normalising
    assert(Password.attempt("ａ" * 1025).isEmpty)
  }

  test("attempt rejects when NFKC expands beyond 1024") {
    assert(Password.attempt("ﬃ" * 342).isEmpty) // 342*3 = 1026
    assert(Password.attempt("ﬃ" * 341).isDefined) // 1023
  }

  test("attempt normalises NFKC and agrees with NewPassword") {
    assertEquals(Password.attempt("ＡＢ").map(_.value), Some("AB"))
  }

  test("toString is redacted on all secret types") {
    val raw = "super secret value!"
    val n = np(raw).getOrElse(fail("valid"))
    assert(!n.toString.contains("secret"))
    assert(!n.password.toString.contains("secret"))
    assert(!Password.attempt(raw).get.toString.contains("secret"))
    val h = PasswordHash.from("$argon2id$v=19$m=16,t=1,p=1$abc$def").get
    assert(!h.toString.contains("argon2id"))
    assert(!h.toString.contains("abc"))
    val t = SecretToken.fromBytes(Array.fill(32)(1.toByte))
    assert(!t.toString.contains(t.value))
    assert(!n.toString.contains(raw))
  }

  test("PasswordHash.from requires the argon2id prefix") {
    assert(PasswordHash.from("$argon2id$x").isDefined)
    assert(PasswordHash.from("$argon2i$x").isEmpty)
    assert(PasswordHash.from("$2a$10$x").isEmpty)
    assert(PasswordHash.from("").isEmpty)
    assert(PasswordHash.from("x$argon2id$").isEmpty)
  }

  property("NewPassword accepts iff NFKC code point count in [12, 256]") {
    forAll(Gen.choose(0, 300), Gen.oneOf('a', 'ａ', 'é')) { (n, c) =>
      NewPassword.from(c.toString * n).isRight == (n >= 12 && n <= 256)
    }
  }

  property("Password.attempt is defined iff within 1024 units") {
    forAll(Gen.choose(0, 1100)) { n => Password.attempt("a" * n).isDefined == (n <= 1024) }
  }
}
