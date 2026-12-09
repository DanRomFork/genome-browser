package genomebrowser.api.comments

import genomebrowser.api.generated.definitions as gen
import genomebrowser.db.comments.ThreadPage
import genomebrowser.domain.comments.*

import java.time.{Instant, OffsetDateTime, ZoneOffset}

object CommentsMapping {
  def thread(t: ThreadDetail): gen.Thread =
    gen.Thread(
      id = t.id.value,
      assembly = t.assembly.value,
      sequence = t.sequence.value,
      start = t.span.start,
      end = t.span.end,
      featureContext = t.featureContext.map(featureContext),
      commentCount = t.commentCount,
      createdAt = time(t.createdAt),
      lastActivityAt = time(t.lastActivityAt),
      comments = t.comments.map(comment).toVector
    )

  def comment(c: CommentView): gen.Comment =
    gen.Comment(
      id = c.id.value,
      status = c.status match {
        case CommentStatus.Visible => gen.Comment.Status.Visible
        case CommentStatus.Hidden  => gen.Comment.Status.Hidden
        case CommentStatus.Deleted => gen.Comment.Status.Deleted
      },
      body = c.body.map(_.value),
      author = c.author.map(author),
      revision = c.revision.map(_.value),
      editedAt = c.editedAt.map(time),
      createdAt = time(c.createdAt),
      mine = c.mine
    )

  def threadSummary(t: ThreadSummary): gen.ThreadSummary =
    gen.ThreadSummary(
      id = t.id.value,
      sequence = t.sequence.value,
      start = t.span.start,
      end = t.span.end,
      commentCount = t.commentCount,
      createdAt = time(t.createdAt),
      lastActivityAt = time(t.lastActivityAt),
      preview = t.preview,
      author = author(t.author),
      featureLabel = t.featureLabel
    )

  def threadPage(p: ThreadPage): gen.ThreadPage =
    gen.ThreadPage(p.threads.map(threadSummary).toVector, p.next.map(_.encode))

  def revisions(list: List[CommentRevision]): gen.CommentRevisions =
    gen.CommentRevisions(
      list.map(r => gen.CommentRevision(r.revision.value, r.body.value, time(r.createdAt))).toVector
    )

  def markerBin(b: MarkerBin): gen.MarkerBin = gen.MarkerBin(b.span.start, b.span.end, b.count)

  def author(a: Author): gen.Author = a match {
    case Author.Named(name) => gen.Author(name.value, deleted = false)
    case Author.DeletedUser => gen.Author(Author.DeletedUserLabel, deleted = true)
  }

  private def featureContext(f: FeatureContext): gen.FeatureContext =
    gen.FeatureContext(f.claim.annotationSet.value, f.claim.featureId, partOut(f.claim.part), f.label)

  private def partOut(p: FeaturePart): gen.FeaturePart = p match {
    case FeaturePart.Gene       => gen.FeaturePart.members.Gene
    case FeaturePart.Transcript => gen.FeaturePart.members.Transcript
    case FeaturePart.Exon       => gen.FeaturePart.members.Exon
    case FeaturePart.Intron     => gen.FeaturePart.members.Intron
  }

  private def time(i: Instant): OffsetDateTime = OffsetDateTime.ofInstant(i, ZoneOffset.UTC)
}
