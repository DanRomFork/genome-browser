package genomebrowser.api

import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.db.accounts.*
import genomebrowser.db.{Database, DbConfig, Migrations}
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.TestDatabase
import io.circe.Json
import munit.catseffect.IOFixture
import munit.{AnyFixture, CatsEffectSuite}
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.http4s.implicits.*
import org.typelevel.ci.*

import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** Committing throwaway databases, so parallel sign-ups really race on separate connections. */
class SignUpConcurrencySuite extends CatsEffectSuite {
  private val database: IOFixture[TestDatabase] = ResourceSuiteLocalFixture("database", TestDatabase.shared)
  override def munitFixtures: Seq[AnyFixture[?]] = super.munitFixtures :+ database
  override def munitIOTimeout: FiniteDuration = 3.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"

  /** A throwaway database, dropped on release (even after a failed test) once its pool is closed. */
  private val throwaway: Resource[IO, DbConfig] =
    Resource
      .make(IO.blocking {
        val db = database()
        val name = "conc_" + UUID.randomUUID().toString.replace("-", "")
        val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
        try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
        finally admin.close()
        (name, DbConfig(db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1"), db.username, db.password, 8))
      }) { case (name, _) =>
        IO.blocking {
          val db = database()
          val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
          try admin.createStatement().execute(s"DROP DATABASE IF EXISTS $name WITH (FORCE)"): Unit
          finally admin.close()
        }.handleErrorWith(_ => IO.unit)
      }
      .map(_._2)

  private val migrated: Resource[IO, Transactor[IO]] =
    for {
      cfg <- throwaway
      xa <- Database.transactor[IO](cfg)
      _ <- Resource.eval(Migrations.migrate[IO](xa.kernel))
    } yield xa

  private def count(xa: Transactor[IO], table: String): IO[Long] =
    (fr"SELECT count(*) FROM " ++ doobie.Fragment.const(table)).query[Long].unique.transact(xa)

  private def post(app: HttpApp[IO], token: String, email: String): IO[(Status, String)] = {
    val b = Json
      .obj(
        "invite_token" -> Json.fromString(token),
        "email" -> Json.fromString(email),
        "display_name" -> Json.fromString("Ann"),
        "password" -> Json.fromString(Pw),
        "accept_terms" -> Json.fromBoolean(true)
      )
      .noSpaces
    val req = Request[IO](Method.POST, uri"/api/v1/signup")
      .withEntity(b)
      .withContentType(`Content-Type`(MediaType.application.json))
      .putHeaders(Header.Raw(ci"Origin", TestApp.Origin))
    app.run(req).flatMap(r => r.bodyText.compile.string.map(t => (r.status, t)))
  }

  private def services(xa: Transactor[IO]) =
    for {
      clock <- Ref.of[IO, Instant](t0)
      hasher <- Argon2PasswordHasher.create[IO](Argon2Params.Fast)
      acc <- AccountService.database[IO](xa, hasher, clock.get)
    } yield (acc, AdminAccounts.database[IO](xa, clock.get), TestApp.withAccounts(xa, t0))

  private def issue(admin: AdminAccounts[IO], email: String): IO[SecretToken] =
    admin.createInvite(EmailAddress.from(email).fold(e => sys.error(e.message), identity)).map {
      case InviteResult.Issued(i)  => i.token
      case InviteResult.EmailInUse => sys.error("in use")
    }

  test("service: N parallel sign-ups with one invite give exactly one SignedUp, the rest InvalidInvite") {
    migrated.use { xa =>
      services(xa).flatMap { case (acc, admin, _) =>
        (0 until 5).toList
          .traverse { run =>
            val email = s"u$run@example.org"
            for {
              tok <- issue(admin, email)
              account = NewAccount.from(tok.value, email, "Ann", Pw, acceptTerms = true).toOption.get
              rs <- List.fill(8)(acc.signUp(account)).parSequence
            } yield rs
          }
          .flatMap { all =>
            for {
              users <- count(xa, "app_user")
              sessions <- count(xa, "session")
            } yield {
              all.foreach { rs =>
                assertEquals(rs.count(_.isInstanceOf[SignUpResult.SignedUp]), 1, rs.toString)
                assertEquals(rs.count(_ == SignUpResult.InvalidInvite), 7, rs.toString)
              }
              assertEquals(users, 5L)
              assertEquals(sessions, 5L)
            }
          }
      }
    }
  }

  test("http: N parallel sign-ups with one invite give one 201 and 400s, one user row, never a 500") {
    migrated.use { xa =>
      services(xa).flatMap { case (_, admin, mkApp) =>
        for {
          a <- mkApp
          tok <- issue(admin, "ann@example.org")
          rs <- List.fill(8)(post(a.app, tok.value, "ann@example.org")).parSequence
          users <- count(xa, "app_user")
          used <- sql"SELECT count(*) FROM invite WHERE used_by IS NOT NULL".query[Long].unique.transact(xa)
        } yield {
          assertEquals(rs.count(_._1 == Status.Created), 1, rs.toString)
          assertEquals(rs.count(_._1 == Status.BadRequest), 7, rs.toString)
          rs.filter(_._1 == Status.BadRequest).foreach { r =>
            assert(r._2.contains("This invite link is invalid or has expired"), r._2)
          }
          assertEquals(users, 1L)
          assertEquals(used, 1L)
        }
      }
    }
  }

  test("service: two invites for one email signed up in parallel give one SignedUp and one EmailTaken") {
    migrated.use { xa =>
      services(xa).flatMap { case (acc, admin, _) =>
        (0 until 10).toList
          .traverse { run =>
            val email = s"v$run@example.org"
            for {
              t1 <- issue(admin, email)
              t2 <- issue(admin, email)
              List(a1, a2) = List(t1, t2)
                .map(t => NewAccount.from(t.value, email, "Ann", Pw, acceptTerms = true).toOption.get)
              rs <- (acc.signUp(a1), acc.signUp(a2)).parTupled
            } yield List(rs._1, rs._2)
          }
          .flatMap { all =>
            count(xa, "app_user").map { users =>
              all.foreach { rs =>
                assertEquals(rs.count(_.isInstanceOf[SignUpResult.SignedUp]), 1, rs.toString)
                assertEquals(rs.count(_ == SignUpResult.EmailTaken), 1, rs.toString)
              }
              assertEquals(users, 10L)
            }
          }
      }
    }
  }

  test("http: two invites for one email in parallel give one 201 and one 409, never a 500") {
    migrated.use { xa =>
      services(xa).flatMap { case (_, admin, mkApp) =>
        mkApp.flatMap { a =>
          (0 until 10).toList
            .traverse { run =>
              val email = s"w$run@example.org"
              for {
                t1 <- issue(admin, email)
                t2 <- issue(admin, email)
                rs <- (post(a.app, t1.value, email), post(a.app, t2.value, email)).parTupled
              } yield List(rs._1, rs._2)
            }
            .flatMap { all =>
              for {
                users <- count(xa, "app_user")
                sessions <- count(xa, "session")
              } yield {
                all.foreach { rs =>
                  assertEquals(rs.map(_._1).sortBy(_.code), List(Status.Created, Status.Conflict), rs.toString)
                }
                assertEquals(users, 10L)
                assertEquals(sessions, 10L)
              }
            }
        }
      }
    }
  }
}
