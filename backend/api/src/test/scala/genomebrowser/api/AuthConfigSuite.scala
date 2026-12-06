package genomebrowser.api

import cats.effect.IO
import cats.effect.std.Env
import genomebrowser.db.ConfigError
import munit.CatsEffectSuite

class AuthConfigSuite extends CatsEffectSuite {
  private def envOf(vars: Map[String, String]): Env[IO] =
    new Env[IO] {
      def get(name: String): IO[Option[String]] = IO.pure(vars.get(name))
      def entries: IO[scala.collection.immutable.Iterable[(String, String)]] = IO.pure(vars)
    }

  private def load(vars: Map[String, String]): IO[AuthConfig] = AuthConfig.load[IO](envOf(vars), implicitly)

  test("defaults: Secure cookie and https://localhost") {
    load(Map.empty).map(c => assertEquals(c, AuthConfig(cookieSecure = true, Set("https://localhost"))))
  }

  test("COOKIE_SECURE accepts true and false") {
    for {
      f <- load(Map("COOKIE_SECURE" -> "false"))
      t <- load(Map("COOKIE_SECURE" -> "true"))
    } yield {
      assert(!f.cookieSecure)
      assert(t.cookieSecure)
    }
  }

  test("COOKIE_SECURE rejects anything else, naming the variable") {
    List("yes", "1", "", "TRUE-ish", "maybe").foldLeft(IO.unit) { (acc, bad) =>
      acc *> interceptIO[ConfigError](load(Map("COOKIE_SECURE" -> bad))).map(e =>
        assert(e.getMessage.contains("COOKIE_SECURE"), e.getMessage)
      )
    }
  }

  test("ALLOWED_ORIGINS is a comma-separated set; whitespace around entries is trimmed") {
    load(Map("ALLOWED_ORIGINS" -> " https://a.example , http://localhost:5173,https://a.example")).map(c =>
      assertEquals(c.allowedOrigins, Set("https://a.example", "http://localhost:5173"))
    )
  }

  test(
    "ALLOWED_ORIGINS rejects a trailing slash, a path, a missing scheme, uppercase, empty entries and an empty value"
  ) {
    val bad = List(
      "https://a.example/",
      "https://a.example/path",
      "a.example",
      "ftp://a.example",
      "https://A.example",
      "https://a.example,",
      "https://a.example,,https://b.example",
      "",
      "https://a.example:123456",
      "https://a.example:80/x",
      "*",
      "null"
    )
    bad.foldLeft(IO.unit) { (acc, b) =>
      acc *> interceptIO[ConfigError](load(Map("ALLOWED_ORIGINS" -> b))).map(e =>
        assert(e.getMessage.contains("ALLOWED_ORIGINS"), s"$b: ${e.getMessage}")
      )
    }
  }

  test("AppConfig carries the auth settings") {
    AppConfig
      .load[IO](envOf(Map("DB_PASSWORD" -> "pw", "COOKIE_SECURE" -> "false")), implicitly)
      .map(c => assertEquals(c.auth, AuthConfig(cookieSecure = false, Set("https://localhost"))))
  }

  test("an invalid auth setting fails AppConfig.load") {
    interceptIO[ConfigError](
      AppConfig.load[IO](envOf(Map("DB_PASSWORD" -> "pw", "COOKIE_SECURE" -> "x")), implicitly)
    )
  }
}
