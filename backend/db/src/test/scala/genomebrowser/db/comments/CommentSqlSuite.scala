package genomebrowser.db.comments

import cats.effect.IO
import doobie.*
import doobie.munit.analysisspec.IOChecker
import genomebrowser.testkit.DatabaseSuite

import java.time.Instant
import java.util.UUID

/** Every B4.3a statement, checked against the real schema. */
class CommentSqlSuite extends DatabaseSuite with IOChecker {
  override def transactor: Transactor[IO] = database().transactor
  import CommentSql.*

  private val t = Instant.parse("2026-12-06T10:00:00Z")
  private val id = UUID.fromString("00000000-0000-0000-0000-000000000001")

  test("lockActiveUser")(check(lockActiveUser(1L)))
  test("assemblyId")(check(assemblyId("GCF_000000001.1")))
  test("resolveSequence")(check(resolveSequence(1L, "chr1")))
  test("annotationSetId")(check(annotationSetId(1L, "set")))
  test("threadOrigin")(check(threadOrigin(id)))
  test("insertThread without feature")(check(insertThread(id, 1L, t, "p", None, None, None, None)))
  test("insertThread with feature")(
    check(insertThread(id, 1L, t, "p", Some(1L), Some("f"), Some("exon"), Some("label")))
  )
  test("insertAnchor")(check(insertAnchor(id, 1L, 1L, 0L, 10L, t)))
  test("insertComment")(check(insertComment(id, id, 1L, "body", t)))
  test("threadCounts")(check(threadCounts(id)))
  test("updateThreadDerived with values")(
    check(updateThreadDerived(id, "visible", 1, Some("p"), Some(1L), Some(t)))
  )
  test("updateThreadDerived without values")(check(updateThreadDerived(id, "deleted", 0, None, None, None)))
  test("threadRows")(check(threadRows(id)))
  test("lockThread")(check(lockThread(id)))
  test("commentOrigin")(check(commentOrigin(id)))
  test("commentThread")(check(commentThread(id)))
  test("lockComment")(check(lockComment(id)))
  test("markDeleted")(check(markDeleted(id, t)))
  test("commentRow")(check(commentRow(id)))
  test("recentCommentTimes")(check(recentCommentTimes(1L, t)))
  test("lockCommentForEdit")(check(lockCommentForEdit(id)))
  test("archiveRevision")(check(archiveRevision(id)))
  test("updateBody")(check(updateBody(id, "new body", 1, t)))
  test("commentRevisions")(check(commentRevisions(id)))
}
