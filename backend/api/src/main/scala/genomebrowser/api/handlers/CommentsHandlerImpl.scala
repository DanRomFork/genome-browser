package genomebrowser.api.handlers

import cats.Monad
import cats.syntax.all.*
import genomebrowser.api.ApiErrors
import genomebrowser.api.comments.CommentsMapping
import genomebrowser.api.generated.comments.CommentsHandler
import genomebrowser.api.generated.comments.CommentsResource.{
  AuthError,
  CreateCommentResponse,
  CreateThreadResponse,
  DeleteCommentResponse,
  EditCommentResponse,
  GetMarkersResponse,
  GetThreadResponse,
  ListCommentRevisionsResponse,
  ListThreadsResponse
}
import genomebrowser.api.generated.definitions.{
  CommentEdit as CommentEditRequest,
  ErrorCode,
  Markers,
  NewComment as NewCommentRequest,
  NewThread as NewThreadRequest
}
import genomebrowser.db.comments.{
  CommentRepository,
  CommentService,
  CreateThreadResult,
  DeleteCommentResult,
  EditCommentResult,
  MarkersResult,
  ReplyResult,
  RevisionsLookup,
  ThreadLookup
}
import genomebrowser.domain.accounts.AuthenticatedUser
import genomebrowser.domain.catalog.{Accession, SequenceName}
import genomebrowser.domain.comments.{
  CommentBody,
  CommentEdit,
  CommentError,
  CommentId,
  NewReply,
  NewThread,
  ThreadCursor,
  ThreadId
}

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
          body.featureContext.map(f => (f.annotationSetId, f.featureId, f.part.value))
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
              case CreateThreadResult.RateLimited(retryAfter) =>
                respond.TooManyRequests(rateLimited, retryAfter.toString)
              case CreateThreadResult.AnnotationUnavailable(set) =>
                respond.ServiceUnavailable(
                  ApiErrors.body(
                    ErrorCode.members.Unavailable,
                    s"The annotation for ${set.value} is not available; try again later"
                  )
                )
            }
        }
    }

  override def createComment(respond: CreateCommentResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      id: UUID,
      cid: UUID,
      body: NewCommentRequest
  ): F[CreateCommentResponse] =
    authContext match {
      case Left(_)   => (respond.Unauthorized(notSignedIn): CreateCommentResponse).pure[F]
      case Right(au) =>
        CommentBody.from(body.body) match {
          case Left(error) =>
            (respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, error.message)): CreateCommentResponse)
              .pure[F]
          case Right(text) =>
            service.reply(au.user.id, ThreadId(id), NewReply(CommentId(cid), text)).map {
              case ReplyResult.Created(comment)  => respond.Created(CommentsMapping.comment(comment))
              case ReplyResult.Replayed(comment) => respond.Ok(CommentsMapping.comment(comment))
              case ReplyResult.NotSignedIn       => respond.Unauthorized(notSignedIn)
              case ReplyResult.ThreadNotFound    =>
                respond.NotFound(ApiErrors.body(ErrorCode.members.NotFound, "No thread with that id"))
              case ReplyResult.Conflict =>
                respond.Conflict(
                  ApiErrors
                    .body(ErrorCode.members.Conflict, "A comment with this id already exists with different content")
                )
              case ReplyResult.ThreadGone  => respond.Gone(ApiErrors.body(ErrorCode.members.Gone, ThreadRemoved))
              case ReplyResult.CommentGone =>
                respond.Gone(ApiErrors.body(ErrorCode.members.Gone, "This comment has been removed"))
              case ReplyResult.RateLimited(retryAfter) =>
                respond.TooManyRequests(rateLimited, retryAfter.toString)
            }
        }
    }

  override def deleteComment(respond: DeleteCommentResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      cid: UUID
  ): F[DeleteCommentResponse] =
    authContext match {
      case Left(_)   => (respond.Unauthorized(notSignedIn): DeleteCommentResponse).pure[F]
      case Right(au) =>
        service.deleteComment(au.user.id, CommentId(cid)).map {
          case DeleteCommentResult.Deleted     => respond.NoContent
          case DeleteCommentResult.NotSignedIn => respond.Unauthorized(notSignedIn)
          case DeleteCommentResult.NotFound    =>
            respond.NotFound(ApiErrors.body(ErrorCode.members.NotFound, "No comment with that id"))
          case DeleteCommentResult.NotAuthor =>
            respond.Forbidden(
              ApiErrors.body(ErrorCode.members.Forbidden, "Only the author can delete this comment")
            )
        }
    }

  override def editComment(respond: EditCommentResponse.type)(
      authContext: Either[AuthError, AuthenticatedUser],
      cid: UUID,
      body: CommentEditRequest
  ): F[EditCommentResponse] =
    authContext match {
      case Left(_)   => (respond.Unauthorized(notSignedIn): EditCommentResponse).pure[F]
      case Right(au) =>
        CommentEdit.from(body.body, body.expectedRevision) match {
          case Left(errors) =>
            (respond.BadRequest(
              ApiErrors.body(ErrorCode.members.InvalidRequest, errors.map(_.message).mkString("; "))
            ): EditCommentResponse).pure[F]
          case Right(edit) =>
            service.editComment(au.user.id, CommentId(cid), edit).map {
              case EditCommentResult.Edited(comment)    => respond.Ok(CommentsMapping.comment(comment))
              case EditCommentResult.Unchanged(comment) => respond.Ok(CommentsMapping.comment(comment))
              case EditCommentResult.NotSignedIn        => respond.Unauthorized(notSignedIn)
              case EditCommentResult.NotFound           => respond.NotFound(notFound("No comment with that id"))
              case EditCommentResult.NotAuthor          =>
                respond.Forbidden(
                  ApiErrors.body(ErrorCode.members.Forbidden, "Only the author can edit this comment")
                )
              case EditCommentResult.Gone =>
                respond.Gone(ApiErrors.body(ErrorCode.members.Gone, "This comment has been removed"))
              case EditCommentResult.Stale =>
                respond.Conflict(
                  ApiErrors.body(ErrorCode.members.Conflict, "This comment has changed since that revision")
                )
            }
        }
    }

  override def getMarkers(respond: GetMarkersResponse.type)(
      asm: String,
      seq: String,
      start: Long,
      end: Long
  ): F[GetMarkersResponse] =
    if (start > end)
      (respond.BadRequest(
        ApiErrors.body(ErrorCode.members.InvalidRequest, CommentError.InvertedRegion.message)
      ): GetMarkersResponse).pure[F]
    else
      Accession.from(asm) match {
        case Left(_) =>
          (respond.NotFound(notFound("No assembly with that accession")): GetMarkersResponse).pure[F]
        case Right(accession) =>
          SequenceName.from(seq) match {
            case Left(_) =>
              (respond.NotFound(notFound(s"No sequence named $seq on this assembly")): GetMarkersResponse).pure[F]
            case Right(name) =>
              repo.markers(accession, name, start, end).map {
                case MarkersResult.Threads(threads) =>
                  respond.Ok(Markers(threads.map(CommentsMapping.threadSummary).toVector, Vector.empty))
                case MarkersResult.Bins(bins) =>
                  respond.Ok(Markers(Vector.empty, bins.map(CommentsMapping.markerBin).toVector))
                case MarkersResult.UnknownAssembly =>
                  respond.NotFound(notFound(s"No assembly with accession ${accession.value}"))
                case MarkersResult.UnknownSequence =>
                  respond.NotFound(notFound(s"No sequence named ${name.value} on this assembly"))
              }
          }
      }

  override def listThreads(
      respond: ListThreadsResponse.type
  )(asm: String, cursor: Option[String]): F[ListThreadsResponse] =
    cursor.map(c => ThreadCursor.decode(c).toRight(())).sequence match {
      case Left(_) =>
        (respond.BadRequest(ApiErrors.body(ErrorCode.members.InvalidRequest, "Invalid cursor")): ListThreadsResponse)
          .pure[F]
      case Right(after) =>
        Accession.from(asm) match {
          case Left(_) =>
            (respond.NotFound(notFound("No assembly with that accession")): ListThreadsResponse).pure[F]
          case Right(accession) =>
            repo.listThreads(accession, after).map {
              case Some(page) =>
                respond.Ok(CommentsMapping.threadPage(page))
              case None => respond.NotFound(notFound(s"No assembly with accession ${accession.value}"))
            }
        }
    }

  override def listCommentRevisions(
      respond: ListCommentRevisionsResponse.type
  )(cid: UUID): F[ListCommentRevisionsResponse] =
    repo.revisions(CommentId(cid)).map {
      case RevisionsLookup.Found(list) => respond.Ok(CommentsMapping.revisions(list))
      case RevisionsLookup.NotFound    => respond.NotFound(notFound("No comment with that id"))
      case RevisionsLookup.Gone        =>
        respond.Gone(ApiErrors.body(ErrorCode.members.Gone, "This comment has been removed"))
    }

  private def notFound(message: String) = ApiErrors.body(ErrorCode.members.NotFound, message)

  private def rateLimited =
    ApiErrors.body(ErrorCode.members.RateLimited, "Too many new comments; try again later")

  private def notSignedIn = ApiErrors.body(ErrorCode.members.Unauthenticated, "Not signed in")
}
