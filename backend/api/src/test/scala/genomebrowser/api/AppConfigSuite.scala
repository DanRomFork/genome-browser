package genomebrowser.api

import cats.effect.IO
import cats.effect.std.Env
import genomebrowser.db.ConfigError
import munit.CatsEffectSuite

class AppConfigSuite extends CatsEffectSuite {
  private def envOf(vars: Map[String, String]): Env[IO] =
    new Env[IO] {
      def get(name: String): IO[Option[String]] = IO.pure(vars.get(name))
      def entries: IO[scala.collection.immutable.Iterable[(String, String)]] = IO.pure(vars)
    }

  private def load(vars: Map[String, String]): IO[AppConfig] = AppConfig.load[IO](envOf(vars), implicitly)

  test("combines server and db configuration") {
    val vars = Map("HOST" -> "127.0.0.1", "PORT" -> "9090", "DB_PASSWORD" -> "pw", "DB_POOL_SIZE" -> "4")
    load(vars).map { c =>
      assertEquals((c.server.host.toString, c.server.port.value), ("127.0.0.1", 9090))
      assertEquals((c.db.password, c.db.poolSize), ("pw", 4))
    }
  }

  test("defaults apply for everything except DB_PASSWORD") {
    load(Map("DB_PASSWORD" -> "pw")).map { c =>
      assertEquals(c.server.port.value, 8080)
      assertEquals(c.db.user, "genome_browser")
    }
  }

  test("missing DB_PASSWORD fails even with valid HOST and PORT") {
    interceptIO[ConfigError](load(Map("HOST" -> "127.0.0.1", "PORT" -> "9090"))).map(e =>
      assertEquals(e.getMessage, "Missing DB_PASSWORD")
    )
  }

  test("invalid PORT fails") {
    interceptIO[ConfigError](load(Map("PORT" -> "x", "DB_PASSWORD" -> "pw")))
  }

  test("toString of the loaded config does not leak the password") {
    load(Map("DB_PASSWORD" -> "very-secret")).map(c => assert(!c.toString.contains("very-secret")))
  }
}
