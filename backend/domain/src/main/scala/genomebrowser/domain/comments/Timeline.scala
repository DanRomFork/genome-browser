package genomebrowser.domain.comments

object Timeline {

  /** Visible items, plus non-visible ones only when a visible item follows them (a flat thread's placeholders). */
  def shown[A](comments: List[A])(status: A => CommentStatus): List[A] = {
    val lastVisible = comments.lastIndexWhere(status(_) == CommentStatus.Visible)
    comments.take(lastVisible + 1)
  }
}
