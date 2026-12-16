import { useEffect, useRef, useState } from 'react'
import { useLocation } from 'react-router'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { Comment } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { useComments } from './CommentsContext'
import { formatTime } from './formatTime'
import { deleteFailureMessage } from './messages'

const DELETED_TEXT = '[deleted]'
const HIDDEN_TEXT = '[removed by a moderator]'

/** The body is a plain text node; the Markdown renderer (F4.1) replaces only this element. */
export function CommentItem({
  comment,
  onDeleted,
  onUnauthorized,
}: {
  comment: Comment
  onDeleted: () => void
  onUnauthorized: () => void
}) {
  if (comment.status !== 'visible') {
    return (
      <article className="comment comment-placeholder">
        <p>{comment.status === 'deleted' ? DELETED_TEXT : HIDDEN_TEXT}</p>
      </article>
    )
  }
  return <VisibleComment comment={comment} onDeleted={onDeleted} onUnauthorized={onUnauthorized} />
}

function VisibleComment({
  comment,
  onDeleted,
  onUnauthorized,
}: {
  comment: Comment
  onDeleted: () => void
  onUnauthorized: () => void
}) {
  const { comments } = useApi()
  const { refresh } = useComments()
  const sessionEnded = useSessionEnded()
  const location = useLocation()
  const { submitting, guard } = useSubmitting()
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | undefined>(undefined)
  const alert = useRef<HTMLDivElement>(null)
  const author = comment.author

  useEffect(() => {
    if (error !== undefined) alert.current?.focus()
  }, [error])

  function remove() {
    void guard(async () => {
      try {
        await comments.deleteComment(comment.id)
        onDeleted()
        refresh()
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          onUnauthorized()
          sessionEnded(location.pathname + location.search)
          return
        }
        const status = e instanceof ApiFailure ? e.status : undefined
        setConfirming(false)
        setError(deleteFailureMessage(e))
        // The comment may already be gone or no longer ours: show the thread as it is now.
        if (status === 403 || status === 404) refresh()
      }
    })
  }

  return (
    <article className="comment">
      <header>
        <span className={author?.deleted ? 'comment-author muted' : 'comment-author'}>
          {author?.display_name ?? 'deleted user'}
        </span>{' '}
        <time dateTime={comment.created_at}>{formatTime(comment.created_at)}</time>
      </header>
      <p className="comment-body">{comment.body}</p>
      {error !== undefined && (
        <div role="alert" tabIndex={-1} ref={alert} className="form-alert">
          {error}
        </div>
      )}
      {comment.mine &&
        (confirming ? (
          <p role="group" aria-label="Delete this comment?">
            Delete this comment?{' '}
            <button type="button" onClick={remove} disabled={submitting}>
              Delete
            </button>{' '}
            <button
              type="button"
              onClick={() => {
                setConfirming(false)
              }}
              disabled={submitting}
            >
              Cancel
            </button>
          </p>
        ) : (
          <p>
            <button
              type="button"
              onClick={() => {
                setError(undefined)
                setConfirming(true)
              }}
            >
              Delete
            </button>
          </p>
        ))}
    </article>
  )
}
