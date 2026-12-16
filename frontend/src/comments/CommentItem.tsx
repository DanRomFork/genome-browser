import { useEffect, useRef, useState } from 'react'
import { useLocation } from 'react-router'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { Comment } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { CommentEditor } from './CommentEditor'
import { CommentHistory } from './CommentHistory'
import { useComments } from './CommentsContext'
import { formatTime } from './formatTime'
import { Markdown } from './Markdown'
import { deleteFailureMessage } from './messages'

const DELETED_TEXT = '[deleted]'
const HIDDEN_TEXT = '[removed by a moderator]'

export function CommentItem({
  comment,
  ...rest
}: {
  comment: Comment
  onDeleted: () => void
  onUnauthorized: () => void
  /** This comment's editor is open. */
  editing: boolean
  /** The viewer may open an editor here: none is open on another comment of the thread. */
  canEdit: boolean
  /** The thread's fetch state: after a 409 the editor waits for the refetch. */
  threadStatus: 'loading' | 'ok' | 'error'
  onEdit: () => void
  onEditDone: () => void
  /** A kept edit to restore into the editor. */
  initialEdit?: { body: string; baseRevision: number }
  reportEdit: (edit: { commentId: string; body: string; baseRevision: number }) => void
}) {
  if (comment.status !== 'visible') {
    return (
      <article className="comment comment-placeholder">
        <p>{comment.status === 'deleted' ? DELETED_TEXT : HIDDEN_TEXT}</p>
      </article>
    )
  }
  return <VisibleComment comment={comment} {...rest} />
}

function VisibleComment({
  comment,
  onDeleted,
  onUnauthorized,
  editing,
  canEdit,
  threadStatus,
  onEdit,
  onEditDone,
  initialEdit,
  reportEdit,
}: {
  comment: Comment
  onDeleted: () => void
  onUnauthorized: () => void
  /** This comment's editor is open. */
  editing: boolean
  /** The viewer may open an editor here: none is open on another comment of the thread. */
  canEdit: boolean
  threadStatus: 'loading' | 'ok' | 'error'
  onEdit: () => void
  onEditDone: () => void
  /** A kept edit to restore into the editor. */
  initialEdit?: { body: string; baseRevision: number }
  reportEdit: (edit: { commentId: string; body: string; baseRevision: number }) => void
}) {
  const { comments } = useApi()
  const { refresh } = useComments()
  const sessionEnded = useSessionEnded()
  const location = useLocation()
  const { submitting, guard } = useSubmitting()
  const [confirming, setConfirming] = useState(false)
  const [error, setError] = useState<string | undefined>(undefined)
  const alert = useRef<HTMLDivElement>(null)
  const editButton = useRef<HTMLButtonElement>(null)
  const wasEditing = useRef(false)
  const author = comment.author

  useEffect(() => {
    if (error !== undefined) alert.current?.focus()
  }, [error])

  // The editor closed (saved, unchanged or cancelled): focus goes back to the Edit button.
  useEffect(() => {
    if (wasEditing.current && !editing) editButton.current?.focus()
    wasEditing.current = editing
  }, [editing])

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
        {comment.edited_at !== undefined && (
          <span className="comment-edited">
            {' '}
            · edited <time dateTime={comment.edited_at}>{formatTime(comment.edited_at)}</time>
          </span>
        )}
      </header>
      {editing ? (
        <CommentEditor
          comment={comment}
          initial={initialEdit}
          threadStatus={threadStatus}
          onDone={onEditDone}
          onUnauthorized={onUnauthorized}
          report={reportEdit}
        />
      ) : (
        <div className="comment-body">
          <Markdown text={comment.body ?? ''} />
        </div>
      )}
      {comment.edited_at !== undefined && <CommentHistory comment={comment} />}
      {error !== undefined && (
        <div role="alert" tabIndex={-1} ref={alert} className="form-alert">
          {error}
        </div>
      )}
      {comment.mine && !editing && (
        <>
          {confirming ? (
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
              {canEdit && comment.revision !== undefined && (
                <>
                  <button
                    type="button"
                    ref={editButton}
                    onClick={() => {
                      setError(undefined)
                      setConfirming(false)
                      onEdit()
                    }}
                  >
                    Edit
                  </button>{' '}
                </>
              )}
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
          )}
        </>
      )}
    </article>
  )
}
