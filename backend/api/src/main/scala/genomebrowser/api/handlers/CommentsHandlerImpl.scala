package genomebrowser.api.handlers

import cats.Monad
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.comments.CommentsMapping
import genomebrowser.api.generated.comments.CommentsHandler
import genomebrowser.api.generated.comments.CommentsResource.{AuthError, CreateThreadResponse, GetThreadResponse}
import genomebrowser.api.generated.definitions.{ErrorCode, NewThread as NewThreadRequest}
import genomebrowser.db.comments.{CommentRepository, CommentService, CreateThreadResult, ThreadLookup}
import genomebrowser.domain.accounts.AuthenticatedUser
import genomebrowser.domain.comments.{NewThread, ThreadId}

import java.util.UUID

final class CommentsHandlerImpl[F[_]: Monad](service: CommentService[F], repo: CommentRepository[F])
    extends CommentsHandler[F, AuthenticatedUser] {
  private val ThreadRemoved = "This thread has been removed"

  override def getThread(respond: GetThreadResponse.type)(
      authContext: Either[AuthError.Forbidden.type, Option[AuthenticatedUser]],
      id: UUID
  ): F[GetThreadResponse] =
    repo.thread(ThreadId(id), authContext.toOption.flatten.map(_.user.id)).map {
      case ThreadLookup.Found(thread) => respond.Ok(CommentsMapping.thread(thread))
      case ThreadLookup.NotFound      =>
        respond.NotFound(ApiErrors.body(ErrorCode.members.NotFound, "No thread with that id"))
      case ThreadLookup.Gone => respond.Gone(ApiErrors.body(ErrorCode.members.Gone, ThreadRemoved))
    }

  override def createThread(respond: CreateThreadResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      id: UUID,
      body: NewThreadRequest
  ): F[CreateThreadResponse] =
    authContext match {
      case Left(_)   => (respond.Unauthorized(notSignedIn): CreateThreadResponse).pure[F]
      case Right(au) =>
        NewThread.from(
          id,
          body.assembly,
          body.sequence,
          body.start,
          body.end,
          body.body,
          body.featureContext.map(f => (f.annotationSetId, f.featureId, f.featureType, f.label))
        ) match {
          case Left(errors) =>
            (respond.BadRequest(
              ApiErrors.body(ErrorCode.members.InvalidRequest, errors.map(_.message).mkString("; "))
            ): CreateThreadResponse).pure[F]
          case Right(request) =>
            service.createThread(au.user.id, request).map {
              case CreateThreadResult.Created(thread)  => respond.Created(CommentsMapping.thread(thread))
              case CreateThreadResult.Replayed(thread) => respond.Ok(CommentsMapping.thread(thread))
              case CreateThreadResult.NotSignedIn      => respond.Unauthorized(notSignedIn)
              case CreateThreadResult.Invalid(message) =>
                respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, message))
              case CreateThreadResult.Conflict =>
                respond.Conflict(
                  ApiErrors
                    .body(ErrorCode.members.Conflict, "A thread with this id already exists with different content")
                )
              case CreateThreadResult.Gone => respond.Gone(ApiErrors.body(ErrorCode.members.Gone, ThreadRemoved))
            }
        }
    }

  private def notSignedIn = ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in")
}
