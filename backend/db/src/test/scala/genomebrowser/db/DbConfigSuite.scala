package genomebrowser.db

import cats.effect.IO
import cats.effect.std.Env
import munit.CatsEffectSuite

class DbConfigSuite extends CatsEffectSuite {
  private val Secret = "s3cr3t-pw-value"

  private def envOf(vars: Map[String, String]): Env[IO] =
    new Env[IO] {
      def get(name: String): IO[Option[String]] = IO.pure(vars.get(name))
      def entries: IO[scala.collection.immutable.Iterable[(String, String)]] = IO.pure(vars)
    }

  private def load(vars: Map[String, String]): IO[DbConfig] = DbConfig.load[IO](envOf(vars), implicitly)

  private val base = Map("DB_PASSWORD" -> Secret)

  test("defaults apply when only DB_PASSWORD is set") {
    load(base).map(c =>
      assertEquals(
        (c.jdbcUrl, c.user, c.password, c.poolSize),
        ("jdbc:postgresql://localhost:5432/genome_browser", "genome_browser", Secret, 10)
      )
    )
  }

  test("overrides are honoured") {
    val vars = base ++ Map("DB_URL" -> "jdbc:postgresql://db:5432/x", "DB_USER" -> "bob", "DB_POOL_SIZE" -> "7")
    load(vars).map(c => assertEquals((c.jdbcUrl, c.user, c.poolSize), ("jdbc:postgresql://db:5432/x", "bob", 7)))
  }

  test("missing DB_PASSWORD fails with ConfigError 'Missing DB_PASSWORD'") {
    interceptIO[ConfigError](load(Map.empty)).map(e => assertEquals(e.getMessage, "Missing DB_PASSWORD"))
  }

  test("empty DB_PASSWORD is treated as missing and not echoed") {
    interceptIO[ConfigError](load(Map("DB_PASSWORD" -> ""))).map(e => assertEquals(e.getMessage, "Missing DB_PASSWORD"))
  }

  test("errors for other variables never contain the password") {
    interceptIO[ConfigError](load(base + ("DB_POOL_SIZE" -> "abc"))).map { e =>
      assert(!e.getMessage.contains(Secret))
      assert(e.getMessage.contains("DB_POOL_SIZE"))
    }
  }

  test("DB_URL not starting with jdbc:postgresql:// fails") {
    interceptIO[ConfigError](load(base + ("DB_URL" -> "jdbc:mysql://x/y"))).map(e =>
      assert(e.getMessage.contains("DB_URL"))
    )
  }

  test("Invalid DB_URL message does not echo the raw value") {
    interceptIO[ConfigError](load(base + ("DB_URL" -> "mysql://u:hunter2@x/y"))).map { e =>
      assert(e.getMessage.contains("DB_URL"), e.getMessage)
      assert(!e.getMessage.contains("hunter2"), e.getMessage)
    }
  }

  test("toString of a URL carrying ?password=secret does not leak it") {
    load(base + ("DB_URL" -> "jdbc:postgresql://h:5432/d?user=u&password=secret")).map(c =>
      assert(!c.toString.contains("secret"), c.toString)
    )
  }

  test("empty DB_USER fails") {
    interceptIO[ConfigError](load(base + ("DB_USER" -> "")))
  }

  List("abc", "0", "1", "51", "-1", "").foreach { v =>
    test(s"DB_POOL_SIZE '$v' fails") {
      interceptIO[ConfigError](load(base + ("DB_POOL_SIZE" -> v)))
    }
  }

  List(2, 50).foreach { n =>
    test(s"DB_POOL_SIZE $n passes") {
      load(base + ("DB_POOL_SIZE" -> n.toString)).map(c => assertEquals(c.poolSize, n))
    }
  }

  test("toString hides the password") {
    load(base).map { c =>
      val s = c.toString
      assert(!s.contains(Secret), s)
      assert(s.contains("password=***"), s)
    }
  }

  test("copy().toString and string interpolation also hide the password") {
    load(base).map(c => assert(!s"${c.copy(poolSize = 3)}".contains(Secret)))
  }
}
