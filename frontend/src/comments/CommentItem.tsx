import type { Comment } from '../api/comments'
import { formatTime } from './formatTime'

const DELETED_TEXT = '[deleted]'
const HIDDEN_TEXT = '[removed by a moderator]'

/** The body is a plain text node; the Markdown renderer (F4.1) replaces only this element. */
export function CommentItem({ comment }: { comment: Comment }) {
  if (comment.status !== 'visible') {
    return (
      <article className="comment comment-placeholder">
        <p>{comment.status === 'deleted' ? DELETED_TEXT : HIDDEN_TEXT}</p>
      </article>
    )
  }
  const author = comment.author
  return (
    <article className="comment">
      <header>
        <span className={author?.deleted ? 'comment-author muted' : 'comment-author'}>
          {author?.display_name ?? 'deleted user'}
        </span>{' '}
        <time dateTime={comment.created_at}>{formatTime(comment.created_at)}</time>
      </header>
      <p className="comment-body">{comment.body}</p>
    </article>
  )
}
