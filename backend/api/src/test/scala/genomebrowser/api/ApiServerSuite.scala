package genomebrowser.api

import cats.effect.{IO, Resource}
import genomebrowser.api.middleware.RequestIds
import genomebrowser.db.DbConfig
import genomebrowser.testkit.{AnnotationFixtures, TestDatabase}
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}
import org.http4s.{Method, Request, Status, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

import scala.concurrent.duration.*

class ApiServerSuite extends CatsEffectSuite {
  private implicit val lf: LoggerFactory[IO] = NoOpFactory[IO]

  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)

  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database

  private def cfg(password: String = database().password): DbConfig =
    DbConfig(database().jdbcUrl, database().username, password, 2)

  private val noData = DataConfig(java.nio.file.Paths.get("definitely-not-a-data-dir"))

  test("app starts against the database and serves health with a request id") {
    ApiServer.app[IO](cfg(), TestApp.DefaultAuth, noData).use { app =>
      app.run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health"))).map { r =>
        assertEquals(r.status, Status.Ok)
        assert(r.headers.get(RequestIds.HeaderName).isDefined)
      }
    }
  }

  test("app starts and /health is 200 with a missing DATA_DIR") {
    ApiServer.app[IO](cfg(), TestApp.DefaultAuth, noData).use { app =>
      app
        .run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health")))
        .map(r => assertEquals(r.status, Status.Ok))
    }
  }

  test("app starts and /health is 200 with an empty DATA_DIR") {
    Resource
      .make(IO.blocking(java.nio.file.Files.createTempDirectory("empty-data")))(d =>
        IO.blocking(java.nio.file.Files.delete(d))
      )
      .flatMap(d => ApiServer.app[IO](cfg(), TestApp.DefaultAuth, DataConfig(d)))
      .use(
        _.run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health")))
          .map(r => assertEquals(r.status, Status.Ok))
      )
  }

  test("app starts and /health is 200 with a populated DATA_DIR") {
    AnnotationFixtures.dataDir
      .flatMap(d => ApiServer.app[IO](cfg(), TestApp.DefaultAuth, DataConfig(d)))
      .use(
        _.run(Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/health")))
          .map(r => assertEquals(r.status, Status.Ok))
      )
  }

  test("unknown path through the full app gives a 404") {
    ApiServer
      .app[IO](cfg(), TestApp.DefaultAuth, noData)
      .use(
        _.run(Request[IO](Method.GET, Uri.unsafeFromString("/nope"))).map(r => assertEquals(r.status, Status.NotFound))
      )
  }

  test("wrong password fails acquisition with an authentication error") {
    ApiServer.app[IO](cfg("definitely-wrong"), TestApp.DefaultAuth, noData).use_.attempt.timeout(15.seconds).map {
      case Left(e) =>
        val chain = Iterator
          .iterate(Option[Throwable](e))(_.flatMap(t => Option(t.getCause)))
          .takeWhile(_.isDefined)
          .flatten
          .toList
        assert(!e.isInstanceOf[java.util.concurrent.TimeoutException], e.toString)
        assert(
          chain.exists(t =>
            Option(t.getMessage).exists(m => m.toLowerCase.contains("authentication") || m.contains("28P01"))
          ),
          chain.map(_.getMessage).toString
        )
      case Right(_) => fail("expected acquisition to fail")
    }
  }

  test("server on an ephemeral port answers over HTTP") {
    import com.comcast.ip4s.*
    val ac = AppConfig(ServerConfig(host"127.0.0.1", port"0"), cfg(), TestApp.DefaultAuth, noData)
    ApiServer.server[IO](ac).use { s =>
      IO.blocking {
        val client = java.net.http.HttpClient.newHttpClient()
        val req = java.net.http.HttpRequest
          .newBuilder(java.net.URI.create(s"http://127.0.0.1:${s.address.getPort}/api/v1/health"))
          .build()
        client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
      }.map { r =>
        assertEquals(r.statusCode(), 200)
        assert(r.headers().firstValue("X-Request-ID").isPresent)
        assert(r.body().contains("ok"))
      }
    }
  }
}
