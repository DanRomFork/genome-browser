package genomebrowser.domain.comments

import genomebrowser.domain.catalog.{Accession, SequenceName}

import java.util.UUID

/** The span is checked against the sequence length by the service (`Span.within`). */
final case class NewThread private (
    id: ThreadId,
    assembly: Accession,
    sequence: SequenceName,
    start: Long,
    end: Long,
    body: CommentBody,
    featureContext: Option[FeatureContext]
)

object NewThread {

  /** Validates every field and reports all failures. The feature context is (set id, feature id, type, label). */
  def from(
      id: UUID,
      assembly: String,
      sequence: String,
      start: Long,
      end: Long,
      body: String,
      featureContext: Option[(String, String, String, String)]
  ): Either[List[CommentError], NewThread] = {
    val acc = Accession.from(assembly).left.map(CommentError.InvalidAccession(_))
    val seq = SequenceName.from(sequence).left.map(CommentError.InvalidSequenceName(_))
    val text = CommentBody.from(body).left.map(List(_))
    val context: Either[List[CommentError], Option[FeatureContext]] = featureContext match {
      case None                                       => Right(None)
      case Some((set, featureId, featureType, label)) =>
        FeatureContext.from(set, featureId, featureType, label).map(Some(_))
    }
    (acc, seq, text, context) match {
      case (Right(a), Right(s), Right(b), Right(c)) => Right(new NewThread(ThreadId(id), a, s, start, end, b, c))
      case _                                        =>
        Left(
          acc.left.toOption.toList ++ seq.left.toOption.toList ++ text.left.getOrElse(Nil) ++ context.left.getOrElse(
            Nil
          )
        )
    }
  }
}
