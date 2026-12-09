package genomebrowser.db.comments

import cats.effect.IO
import cats.syntax.all.*
import doobie.*
import doobie.free.connection as FC
import doobie.implicits.*
import doobie.postgres.implicits.*
import genomebrowser.db.accounts.AccountService
import genomebrowser.db.accounts.AccountTestSupport.*
import genomebrowser.db.annotation.AnnotationIndexes
import genomebrowser.db.catalog.CatalogRegistrar
import genomebrowser.domain.accounts.*
import genomebrowser.domain.catalog.*
import genomebrowser.domain.comments.*
import genomebrowser.testkit.{AnnotationFixtures, CatalogFixtures}

import java.time.Instant
import java.util.UUID

private[comments] object CommentTestSupport {
  val Asm = "GCF_000000001.1"
  val Asm2 = "GCF_000000002.1"
  val Seq1 = "NC_000001.1"
  val Seq2 = "NC_000002.1"
  val Set1 = "ncbi-refseq-test1"
  val OtherSet = "other-set"

  /** Exon 2 of rna-XM_900001.1 (+ strand) in the tiny annotation: [600, 800) on NC_000001.1. */
  val Feature: (String, String, String) = (Set1, "rna-XM_900001.1", "exon")
  val FeatureStart = 600L
  val FeatureEnd = 800L
  val Exon2Label = "exon 2 of transcript XM_900001.1 (gene orxA)"

  /** The tiny assembly's annotation set only; every other (assembly, set) is unavailable. */
  def tinyIndexes: AnnotationIndexes[IO] =
    AnnotationIndexes.fixed[IO](
      Map((AnnotationFixtures.tinyAssembly, AnnotationFixtures.tinySet) -> AnnotationFixtures.tinyIndex)
    )

  private def ok[A](e: Either[CatalogError, A]): A = e.fold(x => sys.error(x.message), identity)

  /** The tiny assembly, plus a second assembly with the same sequences and a different annotation set id. */
  def registerCatalog(xa: Transactor[IO]): IO[Unit] = {
    val t = CatalogFixtures.tiny
    val second = AssemblyRegistration
      .from(
        ok(Accession.from(Asm2)),
        "second",
        t.source,
        Organism("Secundus testensis", ok(TaxonId.from(900001))),
        t.sequences,
        NewAnnotationSet(ok(AnnotationSetId.from(OtherSet)), "NCBI RefSeq", "TEST2")
      )
      .fold(es => sys.error(es.toString), identity)
    val reg = CatalogRegistrar.database[IO](xa)
    reg.register(t) *> reg.register(second).void
  }

  def newThread(
      id: UUID = UUID.randomUUID(),
      assembly: String = Asm,
      sequence: String = Seq1,
      start: Long = 100,
      end: Long = 200,
      body: String = "Is this exon real?",
      feature: Option[(String, String, String)] = None
  ): NewThread =
    NewThread
      .from(id, assembly, sequence, start, end, body, feature)
      .fold(es => sys.error(es.map(_.message).mkString("; ")), identity)

  final case class Env(
      xa: Transactor[IO],
      clock: TestClock,
      comments: CommentService[IO],
      repo: CommentRepository[IO],
      accounts: AccountService[IO]
  ) {
    def user(address: String, name: String = "Ann"): IO[(User, SecretToken)] =
      signUp(xa, clock, accounts, address, name)
    def exec(sql: String): IO[Int] = Fragment.const(sql).update.run.transact(xa)
    def n(sql: String): IO[Long] = count(sql).transact(xa)

    /** Adds a comment directly (replies come with B4.4) and refreshes the thread like a reply would. */
    def addComment(thread: ThreadId, author: UserId, body: String, status: String = "visible"): IO[CommentId] =
      for {
        at <- clock.now
        id = UUID.randomUUID()
        _ <- (CommentSql.insertComment(id, thread.value, author.value, body, at).run *>
          (if (status == "visible") CommentService.refreshThread(thread, Some(at)) else FC.unit))
          .transact(xa)
        _ <- if (status == "visible") IO.unit else setStatus(CommentId(id), status)
      } yield CommentId(id)

    /** Sets a comment's status the way B4.4/B4.7 will and refreshes the derived columns. */
    def setStatus(id: CommentId, status: String): IO[Unit] = {
      val at = Instant.parse("2026-12-06T11:00:00Z")
      (for {
        threadId <- sql"SELECT thread_id FROM comment WHERE id = ${id.value}".query[UUID].unique
        _ <- status match {
          case "hidden"  => sql"UPDATE comment SET status = 'hidden', hidden_at = $at WHERE id = ${id.value}".update.run
          case "deleted" =>
            sql"UPDATE comment SET status = 'deleted', deleted_at = $at WHERE id = ${id.value}".update.run
          case other => sys.error(other)
        }
        _ <- CommentService.refreshThread(ThreadId(threadId), None)
      } yield ()).transact(xa)
    }

    def invariants: IO[List[String]] = CommentTestSupport.invariants(xa)
  }

  def env(xa: Transactor[IO], annotations: AnnotationIndexes[IO] = tinyIndexes): IO[Env] =
    for {
      c <- clock()
      h <- hasher()
      acc <- service(xa, c, h)
      _ <- registerCatalog(xa)
    } yield Env(
      xa,
      c,
      CommentService.database[IO](xa, c.now, annotations),
      CommentRepository.database[IO](xa),
      acc
    )

  /** Same as `env` for a database whose catalog is already registered. */
  def envWithoutCatalog(xa: Transactor[IO], c: TestClock): IO[Env] =
    hasher().flatMap(h => service(xa, c, h)).map { acc =>
      Env(xa, c, CommentService.database[IO](xa, c.now, tinyIndexes), CommentRepository.database[IO](xa), acc)
    }

  /** Reusable consistency check of every thread's derived columns. Empty list means consistent. */
  def invariants(xa: Transactor[IO]): IO[List[String]] = {
    val threads =
      sql"SELECT id, status, comment_count, preview, preview_author_id FROM thread"
        .query[(UUID, String, Int, Option[String], Option[Long])]
        .to[List]
    def comments(id: UUID) =
      sql"SELECT status, body, author_id FROM comment WHERE thread_id = $id ORDER BY seq"
        .query[(String, String, Long)]
        .to[List]
    def badAnchors(id: UUID) =
      sql"""SELECT count(*) FROM anchor_version a JOIN thread t ON t.id = a.thread_id
            WHERE t.id = $id AND a.thread_visible <> (t.status = 'visible')""".query[Long].unique
    // Every comment's edit history: revision = 1 + history rows, numbered exactly 1..revision-1, edited_at set iff
    // revised, history times non-decreasing and none after edited_at, revision 1 written at created_at.
    val revisions =
      sql"SELECT id, revision, edited_at, created_at FROM comment ORDER BY id"
        .query[(UUID, Int, Option[Instant], Instant)]
        .to[List]
    def history(id: UUID) =
      sql"SELECT revision, created_at FROM comment_revision WHERE comment_id = $id ORDER BY revision"
        .query[(Int, Instant)]
        .to[List]
    val revisionProblems = revisions.flatMap(_.flatTraverse { case (id, revision, editedAt, createdAt) =>
      history(id).map { h =>
        List(
          Option.when(h.map(_._1) != (1 until revision).toList)(s"$id: revision $revision but history ${h.map(_._1)}"),
          Option.when(editedAt.isEmpty != (revision == 1))(s"$id: edited_at $editedAt at revision $revision"),
          Option.when(h.map(_._2) != h.map(_._2).sorted)(s"$id: history times not monotonic"),
          Option.when(h.headOption.exists(_._2 != createdAt))(s"$id: revision 1 not written at created_at"),
          Option.when(editedAt.exists(e => h.exists(_._2.isAfter(e))))(s"$id: history after edited_at")
        ).flatten
      }
    })
    (for {
      revs <- revisionProblems
      ts <- threads
      problems <- ts.flatTraverse { case (id, status, count, preview, previewAuthor) =>
        for {
          cs <- comments(id)
          bad <- badAnchors(id)
        } yield {
          val visible = cs.filter(_._1 == "visible")
          val hidden = cs.count(_._1 == "hidden")
          val first = visible.headOption
          List(
            Option.when(count != visible.size)(s"$id: comment_count $count but ${visible.size} visible"),
            Option.when(status != ThreadStatus.of(visible.size, hidden).dbValue)(s"$id: status $status"),
            Option.when(preview != first.map(c => Preview.of(CommentBody.from(c._2).toOption.get)))(
              s"$id: preview $preview"
            ),
            Option.when(previewAuthor != first.map(_._3))(s"$id: preview author $previewAuthor"),
            Option.when(bad != 0)(s"$id: $bad anchors disagree on thread_visible")
          ).flatten
        }
      }
    } yield revs ++ problems).transact(xa)
  }
}
