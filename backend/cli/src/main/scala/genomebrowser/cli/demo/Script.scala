package genomebrowser.cli.demo

import genomebrowser.domain.annotation.Strand

import scala.concurrent.duration.FiniteDuration

final case class PersonKey(value: String)

final case class DemoPerson(key: PersonKey, displayName: String) {
  def email: String = s"${key.value}@demo.test"
}

/** Which gene a scenario wants. `strand = None` accepts either strand; `products` are case-insensitive prefixes in
  * order of preference; `sameGeneAs` is the key of an earlier scenario whose pick is reused.
  */
final case class GeneQuery(
    strand: Option[Strand],
    minExons: Int,
    products: List[String],
    sameGeneAs: Option[String]
)

/** A comment: its author, when it was written, its text, and later edits (each with its own time). */
final case class Post(by: PersonKey, at: FiniteDuration, text: String, edits: List[(FiniteDuration, String)] = Nil)

sealed trait CommentRef

object CommentRef {
  case object Opener extends CommentRef
  final case class ReplyRef(key: String) extends CommentRef
}

sealed trait Step {
  def at: FiniteDuration
}

object Step {
  final case class Reply(key: String, post: Post) extends Step { def at: FiniteDuration = post.at }

  /** By the comment's own author. */
  final case class DeleteComment(target: CommentRef, at: FiniteDuration) extends Step
  final case class Hide(target: CommentRef, at: FiniteDuration) extends Step
  final case class DeleteAccount(person: PersonKey, at: FiniteDuration) extends Step
}

final case class Scenario(
    key: String,
    title: String,
    query: GeneQuery,
    target: Target,
    opener: Post,
    steps: List[Step]
)
