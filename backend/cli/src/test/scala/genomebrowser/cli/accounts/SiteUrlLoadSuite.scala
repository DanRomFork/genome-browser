package genomebrowser.cli.accounts

import cats.effect.IO
import genomebrowser.cli.register.ImportFixtures.fakeEnv
import munit.CatsEffectSuite

class SiteUrlLoadSuite extends CatsEffectSuite {
  test("SITE_URL defaults to https://localhost") {
    SiteUrl.load[IO](fakeEnv(Map.empty), implicitly).map(u => assertEquals(u.value, "https://localhost"))
  }

  test("SITE_URL is read from the environment") {
    SiteUrl
      .load[IO](fakeEnv(Map("SITE_URL" -> "https://genomes.example.org")), implicitly)
      .map(u => assertEquals(u.value, "https://genomes.example.org"))
  }

  test("an invalid SITE_URL fails with 'Invalid SITE_URL' naming the value") {
    SiteUrl
      .load[IO](fakeEnv(Map("SITE_URL" -> "https://localhost/")), implicitly)
      .attempt
      .map(r => assertEquals(r.left.toOption.map(_.getMessage), Some("Invalid SITE_URL: 'https://localhost/'")))
  }
}
