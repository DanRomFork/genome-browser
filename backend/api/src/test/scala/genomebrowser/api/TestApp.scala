package genomebrowser.api

import cats.effect.{IO, Ref}
import doobie.Transactor
import genomebrowser.api.auth.{Authenticator, SessionCookies}
import genomebrowser.api.handlers.{AccountsHandlerImpl, CatalogHandlerImpl, CommentsHandlerImpl, HealthHandlerImpl}
import genomebrowser.db.HealthCheck
import genomebrowser.db.accounts.{
  AccountService,
  AdminAccounts,
  Argon2Params,
  Argon2PasswordHasher,
  ChangePasswordResult,
  DeleteAccountResult,
  LoginResult,
  ResetPasswordResult,
  SessionService,
  SignUpResult
}
import genomebrowser.db.annotation.AnnotationIndexes
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.db.comments.{
  CommentRepository,
  CommentService,
  CreateThreadResult,
  DeleteCommentResult,
  EditCommentResult,
  MarkersResult,
  ReplyResult,
  RevisionsLookup,
  ThreadLookup,
  ThreadPage
}
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.{CommentEdit, CommentId, NewReply, NewThread, ThreadCursor, ThreadId}
import genomebrowser.testkit.AnnotationFixtures
import org.http4s.HttpApp
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

import java.time.Instant

/** Shared wiring for api tests; keeps the suites independent of the handler and middleware signatures. */
object TestApp {
  val Origin = "https://localhost"
  val DefaultAuth: AuthConfig = AuthConfig(cookieSecure = true, allowedOrigins = Set(Origin))

  private implicit val loggerFactory: LoggerFactory[IO] = NoOpFactory[IO]

  /** Account services for suites that do not exercise accounts: nobody can sign in. */
  val noSessions: SessionService[IO] = new SessionService[IO] {
    override def authenticate(token: SecretToken): IO[Option[AuthenticatedUser]] = IO.pure(None)
    override def end(session: TokenHash): IO[Unit] = IO.unit
  }
  val noAccounts: AccountService[IO] = new AccountService[IO] {
    override def signUp(account: NewAccount): IO[SignUpResult] = IO.pure(SignUpResult.InvalidInvite)
    override def logIn(email: String, password: String): IO[LoginResult] = IO.pure(LoginResult.InvalidCredentials)
    override def changePassword(who: AuthenticatedUser, current: String, next: NewPassword): IO[ChangePasswordResult] =
      IO.pure(ChangePasswordResult.WrongPassword)
    override def resetPassword(token: SecretToken, next: NewPassword): IO[ResetPasswordResult] =
      IO.pure(ResetPasswordResult.InvalidToken)
    override def deleteAccount(who: AuthenticatedUser, password: String): IO[DeleteAccountResult] =
      IO.pure(DeleteAccountResult.WrongPassword)
  }

  /** Comments services for suites that do not exercise comments: no threads, nobody can write. */
  val noCommentService: CommentService[IO] = new CommentService[IO] {
    override def createThread(author: UserId, request: NewThread): IO[CreateThreadResult] =
      IO.pure(CreateThreadResult.NotSignedIn)
    override def reply(author: UserId, thread: ThreadId, request: NewReply): IO[ReplyResult] =
      IO.pure(ReplyResult.NotSignedIn)
    override def deleteComment(who: UserId, id: CommentId): IO[DeleteCommentResult] =
      IO.pure(DeleteCommentResult.NotSignedIn)
    override def editComment(who: UserId, id: CommentId, edit: CommentEdit): IO[EditCommentResult] =
      IO.pure(EditCommentResult.NotSignedIn)
  }
  val noCommentRepository: CommentRepository[IO] = new CommentRepository[IO] {
    override def thread(id: ThreadId, viewer: Option[UserId]): IO[ThreadLookup] = IO.pure(ThreadLookup.NotFound)
    override def markers(assembly: Accession, sequence: SequenceName, start: Long, end: Long): IO[MarkersResult] =
      IO.pure(MarkersResult.UnknownAssembly)
    override def listThreads(assembly: Accession, after: Option[ThreadCursor]): IO[Option[ThreadPage]] =
      IO.pure(None)
    override def revisions(id: CommentId): IO[RevisionsLookup] = IO.pure(RevisionsLookup.NotFound)
  }

  def httpApp(
      health: HealthHandlerImpl[IO],
      catalog: CatalogRepository[IO],
      accounts: AccountService[IO] = noAccounts,
      sessions: SessionService[IO] = noSessions,
      auth: AuthConfig = DefaultAuth,
      commentService: CommentService[IO] = noCommentService,
      commentRepository: CommentRepository[IO] = noCommentRepository
  ): HttpApp[IO] =
    ApiServer.httpApp[IO](
      ApiRoutes.Handlers(
        health,
        new CatalogHandlerImpl[IO](catalog),
        new AccountsHandlerImpl[IO](accounts, sessions, new SessionCookies(auth.cookieSecure)),
        new CommentsHandlerImpl[IO](commentService, commentRepository)
      ),
      new Authenticator[IO](sessions),
      auth
    )

  def health(check: HealthCheck[IO]): HealthHandlerImpl[IO] =
    new HealthHandlerImpl[IO](check, NoOpFactory[IO].getLoggerFromName("health"))

  def health(check: HealthCheck[IO], log: org.typelevel.log4cats.Logger[IO]): HealthHandlerImpl[IO] =
    new HealthHandlerImpl[IO](check, log)

  /** The accounts stack over a real database, a controllable clock and a (counting-capable) fast hasher. */
  final case class Accounts(
      app: HttpApp[IO],
      accounts: AccountService[IO],
      sessions: SessionService[IO],
      admin: AdminAccounts[IO],
      clock: Ref[IO, Instant]
  )

  def withAccounts(
      xa: Transactor[IO],
      start: Instant,
      auth: AuthConfig = DefaultAuth,
      decorate: PasswordHasher[IO] => PasswordHasher[IO] = identity
  ): IO[Accounts] =
    for {
      clock <- Ref.of[IO, Instant](start)
      hasher <- Argon2PasswordHasher.create[IO](Argon2Params.Fast).map(decorate)
      accounts <- AccountService.database[IO](xa, hasher, clock.get)
      sessions = SessionService.database[IO](xa, clock.get)
    } yield Accounts(
      httpApp(
        health(HealthCheck.database(xa)),
        CatalogRepository.database(xa),
        accounts,
        sessions,
        auth
      ),
      accounts,
      sessions,
      AdminAccounts.database[IO](xa, clock.get),
      clock
    )

  /** The tiny fixture's annotation, served for its assembly and set only; any other key is unavailable. */
  def tinyIndexes: AnnotationIndexes[IO] =
    AnnotationIndexes.fixed[IO](
      Map((AnnotationFixtures.tinyAssembly, AnnotationFixtures.tinySet) -> AnnotationFixtures.tinyIndex)
    )

  /** No annotation is available: a request with a feature context gets 503. */
  def noIndexes: AnnotationIndexes[IO] = AnnotationIndexes.fixed[IO](Map.empty)

  /** The accounts stack plus comments over the same database and the same controllable clock. */
  def withComments(
      xa: Transactor[IO],
      start: Instant,
      auth: AuthConfig = DefaultAuth,
      annotations: AnnotationIndexes[IO] = tinyIndexes
  ): IO[Accounts] =
    withAccounts(xa, start, auth).map { a =>
      a.copy(app =
        httpApp(
          health(HealthCheck.database(xa)),
          CatalogRepository.database(xa),
          a.accounts,
          a.sessions,
          auth,
          CommentService.database[IO](xa, a.clock.get, annotations),
          CommentRepository.database[IO](xa)
        )
      )
    }
}
