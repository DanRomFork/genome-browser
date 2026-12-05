package genomebrowser.api

import cats.effect.IO
import cats.effect.std.Env
import munit.CatsEffectSuite

class ServerConfigSuite extends CatsEffectSuite {
  private def envOf(vars: Map[String, String]): Env[IO] =
    new Env[IO] {
      def get(name: String): IO[Option[String]] = IO.pure(vars.get(name))
      def entries: IO[scala.collection.immutable.Iterable[(String, String)]] = IO.pure(vars)
    }

  // ip4s Host values are not universal-equals comparable, so compare their rendered form.
  private def assertConfig(vars: Map[String, String], host: String, port: Int): IO[Unit] =
    load(vars).map(c => assertEquals((c.host.toString, c.port.value), (host, port)))

  private def load(vars: Map[String, String]): IO[ServerConfig] =
    ServerConfig.load[IO](envOf(vars), implicitly)

  test("defaults to 0.0.0.0:8080 when HOST and PORT are absent") {
    assertConfig(Map.empty, "0.0.0.0", 8080)
  }

  test("honours valid HOST and PORT overrides") {
    assertConfig(Map("HOST" -> "127.0.0.1", "PORT" -> "9090"), "127.0.0.1", 9090)
  }

  test("overriding only PORT keeps default host") {
    assertConfig(Map("PORT" -> "1234"), "0.0.0.0", 1234)
  }

  test("non-numeric PORT fails") {
    interceptIO[IllegalArgumentException](load(Map("PORT" -> "abc")))
  }

  test("out-of-range PORT fails") {
    interceptIO[IllegalArgumentException](load(Map("PORT" -> "70000")))
  }

  test("invalid HOST fails") {
    interceptIO[IllegalArgumentException](load(Map("HOST" -> "not a host!")))
  }
}
