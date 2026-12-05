package genomebrowser.testkit

import cats.effect.std.Mutex
import cats.effect.unsafe.IORuntime
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import doobie.free.connection as FC
import doobie.util.transactor.{Strategy, Transactor}
import doobie.{ConnectionIO, KleisliInterpreter, LogHandler}
import org.flywaydb.core.Flyway
import org.testcontainers.DockerClientFactory
import org.testcontainers.postgresql.PostgreSQLContainer

import java.sql.{Connection, DriverManager}
import scala.util.Try

final class TestDatabase private (val jdbcUrl: String, val username: String, val password: String) {

  val transactor: Transactor[IO] =
    Transactor.fromDriverManager[IO]("org.postgresql.Driver", jdbcUrl, username, password, None)

  def rollbackTransactor: Resource[IO, Transactor[IO]] =
    for {
      conn <- Resource.make(IO.blocking {
        val c = DriverManager.getConnection(jdbcUrl, username, password)
        try c.setAutoCommit(false)
        catch {
          case e: Throwable =>
            c.close()
            throw e
        }
        c
      })(c => IO.blocking(c.rollback()).guarantee(IO.blocking(c.close())))
      lock <- Resource.eval(Mutex[IO])
    } yield Transactor[IO, Connection](
      conn,
      (c: Connection) => lock.lock.as(c),
      KleisliInterpreter[IO](LogHandler.noop[IO]).ConnectionInterpreter,
      TestDatabase.savepointStrategy
    )

  def rollback[A](f: Transactor[IO] => IO[A]): IO[A] = rollbackTransactor.use(f)
}

object TestDatabase {
  // Matches the postgres image in deploy/compose.yaml; keep both in sync.
  val Image: String = "postgres:18.7-trixie"
  // Keep in sync with genomebrowser.db.Migrations.Location (db depends on testkit only for tests).
  val MigrationLocation: String = "classpath:db/migration"

  private def exec(sql: String): ConnectionIO[Unit] =
    doobie.Fragment.const(sql).update.run.void

  private val savepointStrategy: Strategy = Strategy(
    before = exec("SAVEPOINT testkit"),
    after = exec("RELEASE SAVEPOINT testkit"),
    oops = exec("ROLLBACK TO SAVEPOINT testkit") *> exec("RELEASE SAVEPOINT testkit"),
    always = FC.unit
  )

  def resource: Resource[IO, TestDatabase] =
    Resource
      .make(IO.blocking {
        if (!DockerClientFactory.instance().isDockerAvailable)
          throw new IllegalStateException("testkit: Docker is not reachable; start Docker to run the database tests")
        val c = new PostgreSQLContainer(Image)
        c.start()
        c
      })(c => IO.blocking(c.stop()))
      .evalMap { c =>
        val db = new TestDatabase(c.getJdbcUrl, c.getUsername, c.getPassword)
        IO.blocking(
          Flyway
            .configure()
            .dataSource(db.jdbcUrl, db.username, db.password)
            .locations(MigrationLocation)
            .load()
            .migrate()
        ).as(db)
      }

  // Cached once so a failure (e.g. Docker down) is reported identically and quickly by every suite.
  private lazy val global: Either[Throwable, TestDatabase] = Try {
    val (db, release) = resource.allocated.unsafeRunSync()(IORuntime.global)
    sys.addShutdownHook(release.unsafeRunSync()(IORuntime.global)): Unit
    db
  }.toEither

  def shared: Resource[IO, TestDatabase] = Resource.eval(IO.blocking(global).rethrow)
}
