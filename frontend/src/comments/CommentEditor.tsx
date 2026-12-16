import { useEffect, useId, useRef, useState, type KeyboardEvent, type SubmitEvent } from 'react'
import { useLocation } from 'react-router'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { Comment } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { useComments } from './CommentsContext'
import { Markdown } from './Markdown'
import { EDIT_CONFLICT, EDIT_CONFLICT_CHECKING, EDIT_CONFLICT_UNAVAILABLE, editFailureMessage } from './messages'
import { commentBodyProblem } from './rules'

/** Replaces a comment's body with a form. User text and server messages are rendered as text only. */
export function CommentEditor({
  comment,
  initial,
  threadStatus,
  onDone,
  onUnauthorized,
  report,
}: {
  /** A visible comment of the viewer. */
  comment: Comment
  /** A kept edit after a sign-in. */
  initial?: { body: string; baseRevision: number }
  /** The thread's fetch state: after a 409 the editor waits for the refetch that shows the current version. */
  threadStatus: 'loading' | 'ok' | 'error'
  /** The editor closed: saved, unchanged or cancelled. */
  onDone: () => void
  /** A 401: the thread view keeps the reply and this edit. */
  onUnauthorized: () => void
  /** Tells the thread view the edit in progress, so a 401 elsewhere in the thread can keep it. */
  report: (edit: { commentId: string; body: string; baseRevision: number }) => void
}) {
  const { comments } = useApi()
  const { refresh } = useComments()
  const sessionEnded = useSessionEnded()
  const location = useLocation()
  const here = location.pathname + location.search
  const { submitting, guard } = useSubmitting()
  const [body, setBody] = useState(initial?.body ?? comment.body ?? '')
  // The revision the text started from: what `expected_revision` sends until a 409 shows the user a newer version.
  const [baseRevision] = useState(initial?.baseRevision ?? comment.revision ?? 1)
  const [conflict, setConflict] = useState(false)
  const [problem, setProblem] = useState<string | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  const [failures, setFailures] = useState(0)
  const mounted = useRef(false)
  const textarea = useRef<HTMLTextAreaElement>(null)
  const alert = useRef<HTMLDivElement>(null)
  const fieldId = useId()
  const currentRevision = comment.revision ?? baseRevision
  const showCurrent = conflict && currentRevision !== baseRevision
  let conflictMessage: string | undefined
  if (conflict) {
    if (showCurrent) conflictMessage = EDIT_CONFLICT
    else conflictMessage = threadStatus === 'error' ? EDIT_CONFLICT_UNAVAILABLE : EDIT_CONFLICT_CHECKING
  }
  const message = error ?? conflictMessage

  useEffect(() => {
    mounted.current = true
    const field = textarea.current
    if (field) {
      field.focus()
      field.setSelectionRange(field.value.length, field.value.length)
    }
    return () => {
      mounted.current = false
    }
  }, [])
  useEffect(() => {
    report({ commentId: comment.id, body, baseRevision })
  })
  // After a failed save the textarea was disabled, so focus moves to the message.
  useEffect(() => {
    if (failures > 0) alert.current?.focus()
  }, [failures])

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = commentBodyProblem(body)
    setProblem(found)
    setError(undefined)
    if (found !== undefined) {
      textarea.current?.focus()
      return
    }
    if (body === comment.body) {
      onDone()
      return
    }
    // Always the revision of the version on screen: the text the user started from, or the current one shown after a 409.
    const expected = showCurrent ? currentRevision : baseRevision
    void guard(async () => {
      try {
        await comments.editComment(comment.id, body, expected)
        if (mounted.current) onDone()
        refresh()
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          onUnauthorized()
          sessionEnded(here)
          return
        }
        if (!mounted.current) return
        const status = e instanceof ApiFailure ? e.status : undefined
        if (status === 409) setConflict(true)
        else setError(editFailureMessage(e))
        setFailures((n) => n + 1)
        // The comment may be changed, gone or no longer ours: show the thread as it is now.
        if (status === 403 || status === 404 || status === 409 || status === 410) refresh()
      }
    })
  }

  function keyDown(event: KeyboardEvent<HTMLFormElement>) {
    if (event.key === 'Escape' && !submitting) {
      event.stopPropagation()
      onDone()
    }
  }

  return (
    <form className="comment-editor" noValidate onSubmit={submit} onKeyDown={keyDown} aria-busy={submitting}>
      {message !== undefined && (
        <div role="alert" tabIndex={-1} ref={alert} className="form-alert">
          {message}
        </div>
      )}
      {showCurrent && (
        <div className="comment-current">
          <p className="muted">Current version</p>
          <div className="comment-body">
            <Markdown text={comment.body ?? ''} />
          </div>
        </div>
      )}
      <div className="field">
        <label htmlFor={fieldId}>Edit comment</label>
        <textarea
          id={fieldId}
          name="body"
          ref={textarea}
          rows={5}
          value={body}
          disabled={submitting}
          aria-invalid={problem !== undefined ? true : undefined}
          aria-describedby={problem !== undefined ? `${fieldId}-error` : undefined}
          onChange={(e) => {
            setProblem(undefined)
            setBody(e.target.value)
          }}
        />
        {problem !== undefined && (
          <div id={`${fieldId}-error`} className="field-error">
            {problem}
          </div>
        )}
      </div>
      <p>
        <button type="submit" disabled={submitting}>
          Save
        </button>{' '}
        <button type="button" onClick={onDone} disabled={submitting}>
          Cancel
        </button>
      </p>
    </form>
  )
}
