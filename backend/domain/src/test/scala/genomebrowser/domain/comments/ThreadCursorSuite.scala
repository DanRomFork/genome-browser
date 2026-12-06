package genomebrowser.domain.comments

import munit.ScalaCheckSuite
import org.scalacheck.Prop.forAll
import org.scalacheck.{Gen, Shrink}

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.{Base64, UUID}

class ThreadCursorSuite extends ScalaCheckSuite {
  private implicit def noShrink[A]: Shrink[A] = Shrink.shrinkAny

  private val uuid = UUID.fromString("5f0c0000-0000-4000-8000-00000000abcd")
  private def b64(s: String) = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8))

  test("encode is base64url of micros:uuid, no padding") {
    val c = ThreadCursor(Instant.parse("2026-12-06T10:00:00.123456Z"), ThreadId(uuid))
    val micros = Instant.parse("2026-12-06T10:00:00.123456Z").getEpochSecond * 1000000L + 123456L
    assertEquals(c.encode, b64(s"$micros:$uuid"))
    assert(!c.encode.contains("="))
    assert(c.encode.matches("^[A-Za-z0-9_-]{1,128}$"), c.encode)
    assertEquals(ThreadCursor.decode(c.encode), Some(c))
  }

  test("sub-microsecond precision is truncated") {
    val c = ThreadCursor(Instant.parse("2026-12-06T10:00:00.123456789Z"), ThreadId(uuid))
    assertEquals(
      ThreadCursor.decode(c.encode),
      Some(ThreadCursor(Instant.parse("2026-12-06T10:00:00.123456Z"), ThreadId(uuid)))
    )
  }

  test("pre-epoch and epoch instants round-trip") {
    List(Instant.EPOCH, Instant.parse("1969-12-31T23:59:59.999999Z"), Instant.parse("1900-01-01T00:00:00.5Z")).foreach {
      i =>
        val c = ThreadCursor(i, ThreadId(uuid))
        assertEquals(ThreadCursor.decode(c.encode), Some(c))
    }
  }

  private def decodeRaw(s: String) = ThreadCursor.decode(b64(s))

  test("rejects non-canonical UUIDs") {
    assertEquals(decodeRaw("1:1-1-1-1-1"), None)
    assertEquals(decodeRaw(s"1:${uuid.toString.toUpperCase}"), None)
    assertEquals(decodeRaw(s"1:${uuid.toString.replace("-", "")}"), None)
    assertEquals(decodeRaw(s"1:{$uuid}"), None)
    assertEquals(decodeRaw(s"1:$uuid "), None)
    assertEquals(decodeRaw(s"1:${uuid}0"), None)
    assertEquals(decodeRaw("1:"), None)
    assert(decodeRaw(s"1:$uuid").isDefined)
  }

  test("rejects a bad time or separator") {
    assertEquals(decodeRaw(s"abc:$uuid"), None)
    assertEquals(decodeRaw(s":$uuid"), None)
    assertEquals(decodeRaw(s"1.5:$uuid"), None)
    assertEquals(decodeRaw(s"+1:$uuid"), None)
    assertEquals(decodeRaw(s" 1:$uuid"), None)
    assertEquals(decodeRaw(s"1;$uuid"), None)
    assertEquals(decodeRaw(uuid.toString), None)
    assertEquals(decodeRaw(s"1:$uuid:2"), None)
    assertEquals(decodeRaw(s"9999999999999999999:$uuid"), None)
    assertEquals(decodeRaw(s"1234567890123456789:$uuid"), None) // 19 digits, over the pattern
  }

  test("rejects garbage") {
    assertEquals(ThreadCursor.decode(""), None)
    assertEquals(ThreadCursor.decode("!!!"), None)
    assertEquals(ThreadCursor.decode("a+b/"), None) // standard alphabet, not url-safe
    assertEquals(ThreadCursor.decode("not base64 at all"), None)
    assertEquals(ThreadCursor.decode("A"), None)
  }

  test("rejects bytes that are not UTF-8 text with a valid shape") {
    assertEquals(
      ThreadCursor.decode(Base64.getUrlEncoder.withoutPadding().encodeToString(Array[Byte](-1, -2, -3))),
      None
    )
  }

  property("encode/decode round-trips at microsecond precision") {
    val genInstant = for {
      sec <- Gen.choose(-2000000000L, 4000000000L)
      micro <- Gen.choose(0L, 999999L)
    } yield Instant.ofEpochSecond(sec, micro * 1000L)
    forAll(genInstant, Gen.uuid) { (i, u) =>
      val c = ThreadCursor(i, ThreadId(u))
      assertEquals(ThreadCursor.decode(c.encode), Some(c))
    }
  }

  property("decode never throws on arbitrary input") {
    forAll(Gen.asciiPrintableStr) { s =>
      ThreadCursor.decode(s).isDefined || true
    }
  }
}
