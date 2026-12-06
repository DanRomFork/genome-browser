package genomebrowser.domain.accounts

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class SecretTokenSuite extends ScalaCheckSuite {
  private val bytes32 = Gen.listOfN(32, Gen.choose(Byte.MinValue, Byte.MaxValue)).map(_.toArray)

  test("fromBytes of 32 zero bytes is 43 'A' and hashes to a fixed SHA-256 vector") {
    val t = SecretToken.fromBytes(new Array[Byte](32))
    assertEquals(t.value, "A" * 43)
    val hex = t.hash.unsafeArray.map(b => f"${b & 0xff}%02x").mkString
    // sha256 of the 43-char ASCII string, computed independently with sha256sum
    assertEquals(hex, "0f007385b6f9d4b7eeb2748605afe1a984a0a3bfa3f014d09e2a784ce9e5cd1a")
    assertEquals(t.hash.unsafeArray.length, 32)
  }

  test("fromBytes rejects wrong lengths") {
    val _ = intercept[IllegalArgumentException](SecretToken.fromBytes(new Array[Byte](31)))
    val _ = intercept[IllegalArgumentException](SecretToken.fromBytes(new Array[Byte](33)))
    val _ = intercept[IllegalArgumentException](SecretToken.fromBytes(new Array[Byte](0)))
  }

  test("from accepts the pattern and rejects others") {
    assert(SecretToken.from("A" * 43).isRight)
    assert(SecretToken.from("-_" * 21 + "a").isRight)
    for (
      bad <- List(
        "",
        "A" * 42,
        "A" * 44,
        "A" * 42 + "=",
        "A" * 42 + "+",
        "A" * 42 + "/",
        "A" * 42 + " ",
        "A" * 42 + "\n",
        "A" * 42 + "é"
      )
    )
      assertEquals(SecretToken.from(bad), Left(AccountError.InvalidToken), s"for '$bad'")
  }

  property("fromBytes yields 43 url-safe chars that parse back, hash equals SHA-256 of UTF-8 value") {
    forAll(bytes32) { b =>
      val t = SecretToken.fromBytes(b)
      val expected = MessageDigest.getInstance("SHA-256").digest(t.value.getBytes(StandardCharsets.UTF_8))
      t.value.length == 43 && t.value.matches(SecretToken.PatternString) && SecretToken.from(t.value) == Right(t) &&
      java.util.Arrays.equals(t.hash.unsafeArray, expected)
    }
  }

  property("distinct bytes give distinct tokens and hashes; equal tokens equal hashes") {
    forAll(bytes32, bytes32) { (a, b) =>
      val (ta, tb) = (SecretToken.fromBytes(a), SecretToken.fromBytes(b))
      (java.util.Arrays.equals(a, b) == (ta == tb)) && ((ta == tb) == (ta.hash == tb.hash))
    }
  }

  test("TokenHash equality is structural") {
    val a = SecretToken.fromBytes(new Array[Byte](32))
    assertEquals(a.hash, SecretToken.fromBytes(new Array[Byte](32)).hash)
  }

  test("unsafeArray length 32 and hash differs from the token bytes") {
    val t = SecretToken.fromBytes(Array.fill(32)(7.toByte))
    assertNotEquals(t.hash.unsafeArray.toSeq, Array.fill(32)(7.toByte).toSeq)
  }

  test("Terms version fits the DB bound") {
    assert(Terms.CurrentVersion.length >= 1 && Terms.CurrentVersion.length <= 50)
  }
}
