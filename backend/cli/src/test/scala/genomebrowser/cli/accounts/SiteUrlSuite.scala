package genomebrowser.cli.accounts

import genomebrowser.domain.accounts.SecretToken
import munit.FunSuite

class SiteUrlSuite extends FunSuite {
  private val token = SecretToken.fromBytes(Array.tabulate[Byte](32)(_.toByte))

  for (ok <- List("https://localhost", "http://localhost:5173", "https://genomes.example.org", "http://10.0.0.1:8080"))
    test(s"accepts $ok") {
      assertEquals(SiteUrl.from(ok).map(_.value), Some(ok))
    }

  for (
    bad <- List(
      "https://localhost/",
      "https://localhost/app",
      "https://localhost?x=1",
      "https://localhost#frag",
      "https://localhost ",
      " https://localhost",
      "https://local host",
      "https://localhost\n",
      "ftp://localhost",
      "localhost",
      "//localhost",
      "https://",
      "http://",
      "",
      "javascript://x"
    )
  )
    test(s"rejects '${bad.replace("\n", "\\n")}'") {
      assertEquals(SiteUrl.from(bad), None)
    }

  test("invite link carries the token in the fragment") {
    val link = SiteUrl.from("https://localhost").get.inviteLink(token)
    assertEquals(link, s"https://localhost/signup#invite=${token.value}")
    assertEquals(token.value.length, 43)
  }

  test("reset link carries the token in the fragment") {
    val link = SiteUrl.from("http://localhost:5173").get.resetLink(token)
    assertEquals(link, s"http://localhost:5173/reset-password#token=${token.value}")
  }

  test("no token ever sits in the query or path") {
    val s = SiteUrl.from("https://x.org").get
    List(s.inviteLink(token), s.resetLink(token)).foreach { l =>
      val uri = java.net.URI.create(l)
      assertEquals(Option(uri.getQuery), None)
      assert(uri.getRawFragment.endsWith(token.value))
      assert(!uri.getPath.contains(token.value))
    }
  }
}
