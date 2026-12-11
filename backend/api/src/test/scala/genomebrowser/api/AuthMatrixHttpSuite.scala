package genomebrowser.api

import cats.effect.IO
import cats.syntax.all.*
import doobie.Transactor
import doobie.implicits.*
import genomebrowser.api.contract.ContractValidator
import genomebrowser.db.accounts.*
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.domain.accounts.*
import genomebrowser.testkit.{CatalogFixtures, DatabaseSuite}
import io.circe.Json
import io.swagger.v3.parser.OpenAPIV3Parser
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.typelevel.ci.*

import java.time.{Duration, Instant}
import java.util.UUID
import scala.concurrent.duration.*
import scala.io.Source
import scala.jdk.CollectionConverters.*

/** Ids of the one seeded thread: Ann's opener and Bob's reply. */
private[api] final case class MatrixCtx(th: UUID, opener: UUID, reply: UUID)

private[api] final case class MatrixReq(path: String, payload: Option[Json] = None)

private[api] sealed trait MatrixKind

/** A valid session is required; `ok` is the status of a successful call by Ann. */
private[api] final case class MatrixRequired(ok: Status, build: MatrixCtx => MatrixReq) extends MatrixKind

/** A read that is public or has optional auth: the cookie never changes the outcome. */
private[api] final case class MatrixRead(build: MatrixCtx => MatrixReq) extends MatrixKind

/** A write that is open to everyone (sign up, log in, log out, password reset); only checked for presence. */
private[api] case object MatrixOpen extends MatrixKind

/** Who may call what: every operation in openapi.yaml, as an anonymous visitor, with a garbage cookie, with an expired
  * session, after the account was deleted, and signed in. Every exchange is validated against the spec; a test checks
  * that the table below lists exactly the spec's operations, so a new operation without a row fails.
  */
class AuthMatrixHttpSuite extends DatabaseSuite {
  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val t0 = Instant.parse("2026-12-06T10:00:00Z")
  private val Pw = "correct horse battery"
  private val Origin = TestApp.Origin
  private val Asm = "GCF_000000001.1"
  private val Prefix = "/api/v1"

  private def json(fields: (String, Json)*): Json = Json.obj(fields*)
  private def str(s: String): Json = Json.fromString(s)
  private def newId(): UUID = UUID.randomUUID()

  private def threadJson(text: String): Json =
    json(
      "assembly" -> str(Asm),
      "sequence" -> str("NC_000001.1"),
      "start" -> Json.fromLong(100),
      "end" -> Json.fromLong(200),
      "body" -> str(text)
    )

  /** One row for each operation in openapi.yaml, keyed by (method, path template as written in the spec). */
  private val table: List[((Method, String), MatrixKind)] = List(
    (Method.GET -> "/health") -> MatrixRead(_ => MatrixReq("/health")),
    (Method.GET -> "/assemblies") -> MatrixRead(_ => MatrixReq("/assemblies")),
    (Method.GET -> "/assemblies/{asm}/jbrowse-config") -> MatrixRead(_ =>
      MatrixReq(s"/assemblies/$Asm/jbrowse-config")
    ),
    (Method.POST -> "/signup") -> MatrixOpen,
    (Method.POST -> "/login") -> MatrixOpen,
    (Method.POST -> "/logout") -> MatrixOpen,
    (Method.GET -> "/session") -> MatrixRead(_ => MatrixReq("/session")),
    (Method.GET -> "/me") -> MatrixRequired(Status.Ok, _ => MatrixReq("/me")),
    (Method.DELETE -> "/me") -> MatrixRequired(
      Status.NoContent,
      _ => MatrixReq("/me", Some(json("password" -> str(Pw))))
    ),
    (Method.POST -> "/me/password") -> MatrixRequired(
      Status.NoContent,
      _ =>
        MatrixReq(
          "/me/password",
          Some(json("current_password" -> str(Pw), "new_password" -> str("an entirely new passphrase")))
        )
    ),
    (Method.POST -> "/password-reset") -> MatrixOpen,
    (Method.GET -> "/assemblies/{asm}/markers") -> MatrixRead(_ =>
      MatrixReq(s"/assemblies/$Asm/markers?seq=NC_000001.1&start=0&end=5000")
    ),
    (Method.GET -> "/assemblies/{asm}/threads") -> MatrixRead(_ => MatrixReq(s"/assemblies/$Asm/threads")),
    (Method.GET -> "/threads/{id}") -> MatrixRead(c => MatrixReq(s"/threads/${c.th}")),
    (Method.PUT -> "/threads/{id}") -> MatrixRequired(
      Status.Created,
      _ => MatrixReq(s"/threads/${newId()}", Some(threadJson("a new thread")))
    ),
    (Method.PUT -> "/threads/{id}/comments/{cid}") -> MatrixRequired(
      Status.Created,
      c => MatrixReq(s"/threads/${c.th}/comments/${newId()}", Some(json("body" -> str("a new reply"))))
    ),
    (Method.DELETE -> "/comments/{cid}") -> MatrixRequired(Status.NoContent, c => MatrixReq(s"/comments/${c.opener}")),
    (Method.PATCH -> "/comments/{cid}") -> MatrixRequired(
      Status.Ok,
      c =>
        MatrixReq(
          s"/comments/${c.opener}",
          Some(json("body" -> str("opening, edited"), "expected_revision" -> Json.fromInt(1)))
        )
    ),
    (Method.GET -> "/comments/{cid}/revisions") -> MatrixRead(c => MatrixReq(s"/comments/${c.opener}/revisions"))
  )

  private final class Env(
      val a: TestApp.Accounts,
      val app: HttpApp[IO],
      val ctx: MatrixCtx,
      val ann: String,
      val deleted: String,
      val soonExpired: String
  )

  private def send(app: HttpApp[IO], method: Method, r: MatrixReq, cookie: Option[String]): IO[AccountsRes] = {
    val base = Request[IO](method, Uri.unsafeFromString(Prefix + r.path))
    val withBody =
      r.payload.fold(base)(b => base.withEntity(b.noSpaces).withContentType(`Content-Type`(MediaType.application.json)))
    val withOrigin = if (method == Method.GET) withBody else withBody.putHeaders(Header.Raw(ci"Origin", Origin))
    val withCookie = cookie.fold(withOrigin)(c => withOrigin.putHeaders(Header.Raw(ci"Cookie", s"gb_session=$c")))
    app
      .run(withCookie)
      .flatMap(res => res.bodyText.compile.string.map(t => AccountsRes(res.status, res.headers, t, res)))
  }

  private def user(a: TestApp.Accounts, address: String, name: String): IO[(User, SecretToken)] =
    for {
      inv <- a.admin.createInvite(EmailAddress.from(address).fold(e => fail(e.message), identity))
      token = inv match {
        case InviteResult.Issued(i)  => i.token
        case InviteResult.EmailInUse => fail("in use")
      }
      acct = NewAccount.from(token.value, address, name, Pw, acceptTerms = true).fold(es => fail(es.toString), identity)
      res <- a.accounts.signUp(acct)
    } yield res match {
      case SignUpResult.SignedUp(u, s) => (u, s)
      case other                       => fail(s"$other")
    }

  /** Ann opens a thread, Bob replies; Dave's account is deleted (his old cookie is kept); Fay's session is kept to age.
    */
  private def env(xa: Transactor[IO]): IO[Env] =
    for {
      a <- TestApp.withComments(xa, t0)
      _ <- CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny)
      ann <- user(a, "ann@example.org", "Ann")
      bob <- user(a, "bob@example.org", "Bob")
      dave <- user(a, "dave@example.org", "Dave")
      fay <- user(a, "fay@example.org", "Fay")
      app = ContractValidator.validating(a.app)
      th = newId()
      reply = newId()
      opened <- send(app, Method.PUT, MatrixReq(s"/threads/$th", Some(threadJson("opening"))), Some(ann._2.value))
      _ = assertEquals(opened.status, Status.Created, opened.text)
      replied <- send(
        app,
        Method.PUT,
        MatrixReq(s"/threads/$th/comments/$reply", Some(json("body" -> str("a reply")))),
        Some(bob._2.value)
      )
      _ = assertEquals(replied.status, Status.Created, replied.text)
      opener = opened.json.hcursor.downField("comments").downArray.get[UUID]("id").fold(e => fail(e.toString), identity)
      // positive controls: both cookies are live until Dave's account is deleted and Fay's session is aged
      daveBefore <- send(app, Method.GET, MatrixReq("/me"), Some(dave._2.value))
      fayBefore <- send(app, Method.GET, MatrixReq("/me"), Some(fay._2.value))
      _ = assertEquals((daveBefore.status, fayBefore.status), (Status.Ok, Status.Ok))
      au <- a.sessions.authenticate(dave._2)
      _ <- a.accounts.deleteAccount(au.getOrElse(fail("no session")), Pw)
    } yield new Env(a, app, MatrixCtx(th, opener, reply), ann._2.value, dave._2.value, fay._2.value)

  private def ageSessions(e: Env): IO[Unit] =
    e.a.clock.update(_.plus(AccountPolicy.SessionIdleTimeout).plus(Duration.ofDays(1)))

  /** Row counts of the tables a rejected write must leave alone. */
  private def snapshot(xa: Transactor[IO]): IO[List[Long]] =
    List(
      "SELECT count(*) FROM thread",
      "SELECT count(*) FROM comment",
      "SELECT count(*) FROM comment_revision",
      "SELECT count(*) FROM app_user WHERE status = 'active'",
      "SELECT count(*) FROM session",
      "SELECT count(*) FROM password_reset",
      "SELECT count(*) FROM login_failure"
    ).traverse(q => doobie.Fragment.const(q).query[Long].unique.transact(xa))

  // The table matches the spec ----------------------------------------------------------------------------------------

  private def spec = {
    val src = Source.fromResource("openapi.yaml")("UTF-8")
    val text =
      try src.mkString
      finally src.close()
    new OpenAPIV3Parser().readContents(text).getOpenAPI
  }

  private def specOperations: List[((Method, String), Boolean)] =
    spec.getPaths.asScala.toList.flatMap { case (p, item) =>
      item.readOperationsMap.asScala.toList.map { case (m, op) =>
        val security = Option(op.getSecurity).map(_.asScala.toList).getOrElse(Nil)
        // A session is required when there is at least one alternative and none of them is the empty `{}`.
        (Method.fromString(m.name).fold(e => fail(e.toString), identity) -> p) ->
          (security.nonEmpty && security.forall(r => !r.isEmpty))
      }
    }

  test("the table has exactly one row for each operation in openapi.yaml") {
    val fromSpec = specOperations.map(_._1)
    assert(fromSpec.nonEmpty)
    assertEquals(fromSpec.toSet.size, fromSpec.size)
    assertEquals(table.map(_._1).toSet, fromSpec.toSet, "add a row to the table for each new operation")
    assertEquals(table.map(_._1).toSet.size, table.size, "duplicate row")
  }

  test("a row is Required exactly when the spec requires the session cookie") {
    val required = specOperations.toMap
    table.foreach { case (op, kind) =>
      val isRequired = kind match {
        case _: MatrixRequired => true
        case _                 => false
      }
      assertEquals(isRequired, required(op), s"$op")
    }
  }

  // Required: 401 for everything but a live session ----------------------------------------------------------------

  table.collect { case (op, k: MatrixRequired) => (op, k) }.foreach { case ((method, template), k) =>
    dbTest(s"$method $template: 401 without a session, with a garbage, deleted-account or expired one; Ann is let in") {
      xa =>
        env(xa).flatMap { e =>
          def rejected(name: String, cookie: Option[String]): IO[Unit] =
            for {
              before <- snapshot(xa)
              r <- send(e.app, method, k.build(e.ctx), cookie)
              after <- snapshot(xa)
            } yield {
              assertEquals(r.status, Status.Unauthorized, s"$name: ${r.text}")
              assertEquals(r.code, "unauthenticated", name)
              assertEquals(r.message, "Not signed in", name)
              assertEquals(after, before, s"$name wrote something")
            }
          for {
            _ <- rejected("no cookie", None)
            _ <- rejected("garbage cookie", Some("garbage"))
            _ <- rejected("well-formed unknown cookie", Some("A" * 43))
            _ <- rejected("deleted account", Some(e.deleted))
            ok <- send(e.app, method, k.build(e.ctx), Some(e.ann))
            // Fay's session was never used; after the idle timeout it is expired.
            _ <- ageSessions(e)
            _ <- rejected("expired session", Some(e.soonExpired))
          } yield assertEquals(ok.status, k.ok, ok.text)
        }
    }
  }

  // Reads: the cookie never matters --------------------------------------------------------------------------------

  table.collect { case (op, k: MatrixRead) => (op, k) }.foreach { case ((method, template), k) =>
    dbTest(s"$method $template: 200 for anyone; a garbage, deleted-account or expired cookie reads as anonymous") {
      xa =>
        env(xa).flatMap { e =>
          val req = k.build(e.ctx)
          for {
            anon <- send(e.app, method, req, None)
            garbage <- send(e.app, method, req, Some("garbage"))
            deleted <- send(e.app, method, req, Some(e.deleted))
            signedIn <- send(e.app, method, req, Some(e.ann))
            _ <- ageSessions(e)
            expired <- send(e.app, method, req, Some(e.soonExpired))
          } yield {
            List(anon, garbage, deleted, signedIn, expired).foreach(r => assertEquals(r.status, Status.Ok, r.text))
            List(garbage, deleted, expired).foreach(r => assertEquals(r.text, anon.text))
          }
        }
    }
  }

  // Open writes

  // Each open write, called with a garbage cookie and a body that reaches the handler: it is never turned away
  // for lack of a session, but fails (or succeeds) on its own terms.
  private val openCases: List[((Method, String), Json, Status, String)] = List(
    (
      (Method.POST -> "/signup"),
      json(
        "invite_token" -> str("A" * 43),
        "email" -> str("new@example.org"),
        "display_name" -> str("New"),
        "password" -> str(Pw),
        "accept_terms" -> Json.fromBoolean(true)
      ),
      Status.BadRequest,
      "This invite link is invalid or has expired"
    ),
    (
      (Method.POST -> "/login"),
      json("email" -> str("ann@example.org"), "password" -> str("not the password at all")),
      Status.Unauthorized,
      "Email or password is incorrect"
    ),
    (
      (Method.POST -> "/password-reset"),
      json("reset_token" -> str("A" * 43), "new_password" -> str("an entirely new passphrase")),
      Status.BadRequest,
      "This reset link is invalid or has expired"
    )
  )

  test("every open operation in the table has a case below") {
    assertEquals(
      table.collect { case (op, MatrixOpen) => op }.toSet - (Method.POST -> "/logout"),
      openCases.map(_._1).toSet
    )
  }

  openCases.foreach { case ((method, template), payload, status, message) =>
    dbTest(s"$method $template is open: a garbage cookie gets its own answer ($status), not 'Not signed in'") { xa =>
      env(xa).flatMap { e =>
        for {
          anon <- send(e.app, method, MatrixReq(template, Some(payload)), None)
          garbage <- send(e.app, method, MatrixReq(template, Some(payload)), Some("garbage"))
        } yield List(anon, garbage).foreach { r =>
          assertEquals(r.status, status, r.text)
          assertEquals(r.message, message)
        }
      }
    }
  }

  dbTest("POST /logout: 204 with the clearing cookie for no session, a garbage, a deleted-account and an expired one") {
    xa =>
      env(xa).flatMap { e =>
        for {
          anon <- send(e.app, Method.POST, MatrixReq("/logout"), None)
          garbage <- send(e.app, Method.POST, MatrixReq("/logout"), Some("garbage"))
          deleted <- send(e.app, Method.POST, MatrixReq("/logout"), Some(e.deleted))
          _ <- ageSessions(e)
          expired <- send(e.app, Method.POST, MatrixReq("/logout"), Some(e.soonExpired))
        } yield List(anon, garbage, deleted, expired).foreach { r =>
          assertEquals(r.status, Status.NoContent, r.text)
          assert(r.cookie.exists(_.startsWith("gb_session=")), r.headers.toString)
        }
      }
  }
}
