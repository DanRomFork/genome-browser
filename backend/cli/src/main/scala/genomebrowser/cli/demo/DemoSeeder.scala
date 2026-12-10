package genomebrowser.cli.demo

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import genomebrowser.db.accounts.{
  DeleteAccountResult,
  InviteResult,
  LoginResult,
  ResetLinkResult,
  ResetPasswordResult,
  SecretTokens,
  SignUpResult
}
import genomebrowser.db.comments.*
import genomebrowser.domain.accounts.{AuthenticatedUser, EmailAddress, NewAccount, NewPassword, SecretToken, UserId}
import genomebrowser.domain.comments.{Author, CommentEdit, CommentId, CommentStatus, NewReply}

import java.time.Instant
import scala.concurrent.duration.FiniteDuration

sealed trait ScenarioOutcome

object ScenarioOutcome {

  /** At least one write. */
  case object Created extends ScenarioOutcome

  /** Every step was a replay. */
  case object AlreadyThere extends ScenarioOutcome
  final case class Conflict(reason: String) extends ScenarioOutcome
}

/** Executes a plan through the services. Every step counts as done when it is a replay, so a second run writes nothing
  * and an interrupted run is completed. A conflict (an id taken by other content, a thread removed by hand) stops that
  * scenario only; anything that can only mean a bug in the script fails the whole run.
  */
final class DemoSeeder(services: DemoServices, people: List[DemoPerson] = DemoScript.people) {

  private type Result = Either[String, Boolean]

  private val done: IO[Result] = IO.pure(Right(false))
  private val wrote: IO[Result] = IO.pure(Right(true))
  private def conflict(reason: String): IO[Result] = IO.pure(Left(reason))

  private def bug[A](scenario: String, what: String): IO[A] =
    IO.raiseError(new IllegalStateException(s"seed-demo script bug in scenario $scenario: $what"))

  /** Runs each thread's events in time order with the clock set to `base + offset`. */
  def seed(
      plan: DemoPlan,
      base: Instant,
      onDone: (PlannedThread, ScenarioOutcome) => IO[Unit] = (_, _) => IO.unit
  ): IO[List[(PlannedThread, ScenarioOutcome)]] =
    Ref.of[IO, Map[PersonKey, UserId]](Map.empty).flatMap { users =>
      plan.threads.traverse(t => new Run(plan, t, base, users).run.flatTap(onDone(t, _)).tupleLeft(t))
    }

  private final class Run(plan: DemoPlan, t: PlannedThread, base: Instant, users: Ref[IO, Map[PersonKey, UserId]]) {
    private val threadId = t.request.id
    private val accession = plan.assembly.accession

    private def at(offset: FiniteDuration): IO[Unit] =
      services.clock.set(base.plusNanos(offset.toNanos))

    def run: IO[ScenarioOutcome] =
      services.repository.thread(threadId, None).flatMap {
        case ThreadLookup.Gone => IO.pure(ScenarioOutcome.Conflict("the thread is hidden or deleted"))
        case found             =>
          val gone = found match {
            case ThreadLookup.Found(detail) => goneAuthors(detail.comments.map(c => c.id -> c.author))
            case _                          => Set.empty[PersonKey]
          }
          val steps = create(gone) :: t.events.map(event(_, gone))
          steps
            .foldLeftM[IO, Result](Right(false)) {
              case (Left(reason), _)  => IO.pure(Left(reason))
              case (Right(w), action) => action.map(_.map(_ || w))
            }
            .map {
              case Left(reason) => ScenarioOutcome.Conflict(reason)
              case Right(true)  => ScenarioOutcome.Created
              case Right(false) => ScenarioOutcome.AlreadyThere
            }
      }

    // People whose account the scenario deletes and whose comment in the thread already shows as "deleted user":
    // their account is gone, and ensuring them again would create a new account under the freed email.
    private def goneAuthors(comments: List[(CommentId, Option[Author])]): Set[PersonKey] = {
      val deleters = t.events.collect { case PlannedEvent.DeleteAccount(p, _) => p }.toSet
      val byComment = comments.toMap
      val openerId = comments.headOption.map(_._1)
      val authored: List[(PersonKey, Option[CommentId])] =
        (t.author -> openerId) :: t.events.collect { case PlannedEvent.Reply(id, by, _, _) => by -> Some(id) }
      authored.collect {
        case (p, Some(id)) if deleters.contains(p) && byComment.get(id).flatten.contains(Author.DeletedUser) => p
      }.toSet
    }

    private def create(gone: Set[PersonKey]): IO[Result] =
      if (gone.contains(t.author)) done
      else
        user(t.author).flatMap { uid =>
          at(t.at) *> services.comments.createThread(uid, t.request).flatMap {
            case CreateThreadResult.Created(_)  => wrote
            case CreateThreadResult.Replayed(_) => done
            case CreateThreadResult.Conflict => conflict(s"thread id ${threadId.value} is taken by different content")
            case CreateThreadResult.Gone     => conflict("the thread is hidden or deleted")
            case other                       => bug(t.scenario, s"creating the thread gave $other")
          }
        }

    private def event(e: PlannedEvent, gone: Set[PersonKey]): IO[Result] = e match {
      case PlannedEvent.Reply(id, by, body, when) =>
        if (gone.contains(by)) done
        else
          user(by).flatMap { uid =>
            at(when) *> services.comments
              .reply(uid, threadId, NewReply(id, body))
              .flatMap {
                case ReplyResult.Created(_)  => wrote
                case ReplyResult.Replayed(_) => done
                case ReplyResult.CommentGone => done
                case ReplyResult.Conflict    => conflict(s"comment id ${id.value} is taken by different content")
                case ReplyResult.ThreadGone  => conflict("the thread is hidden or deleted")
                case other                   => bug(t.scenario, s"replying gave $other")
              }
          }
      case edit: PlannedEvent.Edit =>
        if (gone.contains(edit.by)) done else editComment(edit)
      case PlannedEvent.Delete(target, by, when) =>
        if (gone.contains(by)) done else deleteComment(target, by, when)
      case PlannedEvent.Hide(target, when) =>
        commentId(target).flatMap { id =>
          at(when) *> services.moderation.hide(id).flatMap {
            case HideCommentResult.Hidden(_)        => wrote
            case HideCommentResult.AlreadyHidden(_) => done
            case HideCommentResult.IsDeleted        => conflict(s"comment ${id.value} is deleted and cannot be hidden")
            case HideCommentResult.NotFound         => conflict(s"comment ${id.value} does not exist")
          }
        }
      case PlannedEvent.DeleteAccount(person, when) =>
        if (gone.contains(person)) done else deleteAccount(person, when)
    }

    private def editComment(e: PlannedEvent.Edit): IO[Result] =
      for {
        id <- commentId(e.target)
        uid <- user(e.by)
        edit <- IO.fromEither(
          CommentEdit
            .from(e.body.value, e.revision.value - 1)
            .leftMap(es => new IllegalStateException(es.map(_.message).mkString("; ")))
        )
        _ <- at(e.at)
        result <- services.comments.editComment(uid, id, edit).flatMap {
          case EditCommentResult.Edited(_)    => wrote
          case EditCommentResult.Unchanged(_) => done
          // A current revision >= r counts as done even if the author edited the text since: replays compare the
          // origin only, by design.
          case EditCommentResult.Stale =>
            services.repository.revisions(id).flatMap {
              case RevisionsLookup.Found(revs) if revs.exists(_.revision.value >= e.revision.value) => done
              case _ => conflict(s"comment ${id.value} was edited elsewhere")
            }
          // A comment the script removes later is already removed when an earlier edit is replayed.
          case EditCommentResult.Gone if removedLater(e.target, e.at) => done
          case EditCommentResult.Gone                                 => conflict(s"comment ${id.value} was removed")
          case EditCommentResult.NotFound                             => conflict(s"comment ${id.value} does not exist")
          case EditCommentResult.NotAuthor => conflict(s"comment ${id.value} belongs to someone else")
          case other                       => bug(t.scenario, s"editing gave $other")
        }
      } yield result

    private def removedLater(target: CommentRef, after: FiniteDuration): Boolean =
      t.events.exists {
        case PlannedEvent.Delete(tg, _, when) => tg == target && when > after
        case PlannedEvent.Hide(tg, when)      => tg == target && when > after
        case _                                => false
      }

    private def deleteComment(
        target: CommentRef,
        by: PersonKey,
        when: FiniteDuration
    ): IO[Result] =
      commentId(target).flatMap { id =>
        // A repeated delete succeeds again, so ask first to tell a replay from a write.
        services.repository.thread(threadId, None).flatMap {
          case ThreadLookup.Found(d) if d.comments.exists(c => c.id == id && c.status == CommentStatus.Deleted) => done
          case _                                                                                                =>
            user(by).flatMap { uid =>
              at(when) *> services.comments.deleteComment(uid, id).flatMap {
                case DeleteCommentResult.Deleted   => wrote
                case DeleteCommentResult.NotFound  => conflict(s"comment ${id.value} does not exist")
                case DeleteCommentResult.NotAuthor => conflict(s"comment ${id.value} belongs to someone else")
                case other                         => bug(t.scenario, s"deleting gave $other")
              }
            }
        }
      }

    // Each assembly's seed signs up and deletes the departed user on its own, so a multi-assembly run leaves one
    // deleted-user account per assembly.
    // Reset link, new random password, log in, delete: works whether or not the person ever had a password we know,
    // and finishes a run that stopped before the deletion.
    private def deleteAccount(person: PersonKey, when: FiniteDuration): IO[Result] = {
      val demo = demoPerson(person)
      for {
        email <- parseEmail(demo)
        _ <- at(when)
        link <- services.admin.createResetLink(email)
        result <- link match {
          case ResetLinkResult.NoSuchUser     => done
          case ResetLinkResult.Issued(issued) =>
            for {
              secret <- SecretTokens.generate[IO]
              password <- IO.fromEither(
                NewPassword.from(secret.value).leftMap(e => new IllegalStateException(e.message))
              )
              reset <- services.accounts.resetPassword(issued.token, password)
              _ <- reset match {
                case ResetPasswordResult.Reset => IO.unit
                case other => bug[Unit](t.scenario, s"resetting ${person.value}'s password gave $other")
              }
              login <- services.accounts.logIn(demo.email, secret.value)
              session <- login match {
                case LoginResult.LoggedIn(_, s) => IO.pure(s)
                case other                      => bug[SecretToken](t.scenario, s"logging in gave $other")
              }
              _ <- (for {
                auth <- services.sessions.authenticate(session)
                who <- auth.fold(
                  bug[AuthenticatedUser](t.scenario, "the new session is invalid")
                )(IO.pure)
                deleted <- services.accounts.deleteAccount(who, secret.value)
                _ <- deleted match {
                  case DeleteAccountResult.Deleted => IO.unit
                  case other => bug[Unit](t.scenario, s"deleting ${person.value}'s account gave $other")
                }
              } yield ()).onError { case _ => services.sessions.end(session.hash).attempt.void }
              _ <- users.update(_ - person)
            } yield Right(true): Result
        }
      } yield result
    }

    private def commentId(ref: CommentRef): IO[CommentId] = ref match {
      case CommentRef.ReplyRef(key) => IO.pure(DemoPlan.commentId(accession, t.scenario, key))
      case CommentRef.Opener        =>
        services.repository.thread(threadId, None).flatMap {
          case ThreadLookup.Found(d) if d.comments.nonEmpty => IO.pure(d.comments.head.id)
          case other => bug(t.scenario, s"the opener's thread is not readable: $other")
        }
    }

    private def demoPerson(key: PersonKey): DemoPerson =
      people.find(_.key == key).getOrElse(throw new IllegalStateException(s"unknown demo person ${key.value}"))

    private def parseEmail(person: DemoPerson): IO[EmailAddress] =
      IO.fromEither(EmailAddress.from(person.email).leftMap(e => new IllegalStateException(e.message)))

    /** The person's active account, created (at the start of the seeded period) when it does not exist. */
    private def user(key: PersonKey): IO[UserId] =
      users.get.map(_.get(key)).flatMap {
        case Some(id) => IO.pure(id)
        case None     =>
          val person = demoPerson(key)
          services.clock.set(base) *>
            services.admin.listUsers
              .map(_.find(u => u.status == "active" && u.email.exists(_.value == person.email)).map(_.id))
              .flatMap(_.fold(signUp(person))(IO.pure))
              .flatTap(id => users.update(_ + (key -> id)))
      }

    // The password is random and dropped at once, and the sign-up session is ended; `reset-link create` gets a
    // presenter in.
    private def signUp(person: DemoPerson): IO[UserId] =
      for {
        email <- parseEmail(person)
        invite <- services.admin.createInvite(email).flatMap {
          case InviteResult.Issued(issued) => IO.pure(issued.token)
          case InviteResult.EmailInUse     =>
            bug[SecretToken](t.scenario, s"${person.email} is in use")
        }
        secret <- SecretTokens.generate[IO]
        account <- IO.fromEither(
          NewAccount
            .from(invite.value, person.email, person.displayName, secret.value, acceptTerms = true)
            .leftMap(es => new IllegalStateException(es.map(_.message).mkString("; ")))
        )
        signedUp <- services.accounts.signUp(account)
        id <- signedUp match {
          case SignUpResult.SignedUp(user, session) => services.sessions.end(session.hash).as(user.id)
          case other => bug[UserId](t.scenario, s"signing up ${person.email} gave $other")
        }
      } yield id
  }
}
