import { useCallback, useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { useSession } from '../account/SessionContext'
import { useApi } from '../api/ApiContext'
import type { Thread } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { displayLocation, paddedRegion, type Region } from '../genome/location'
import { useAsync } from '../genome/useAsync'
import { CommentItem } from './CommentItem'
import { useComments } from './CommentsContext'
import { keepEdit, keepReply, takeEdit } from './draftStore'
import { isThreadId } from './markers'
import { ReplyForm } from './ReplyForm'

export function ThreadView({
  threadId,
  accession,
  focusHeading,
  onFocused,
  onClose,
  onShow,
}: {
  threadId: string
  accession: string
  focusHeading: boolean
  onFocused: () => void
  onClose: () => void
  onShow: (region: Region) => void
}) {
  const { comments } = useApi()
  const { threadVersion } = useComments()
  const load = useCallback(
    (signal: AbortSignal) => {
      return isThreadId(threadId)
        ? comments.getThread(threadId, signal)
        : Promise.reject(new ApiFailure(404, 'Not a thread id', 'not_found'))
    },
    [comments, threadId],
  )
  const thread = useAsync(load, threadVersion)
  // The last thread that arrived: shown while a refetch (after a write) is under way, so the forms keep their state.
  const [previous, setPrevious] = useState<Thread>()
  if (thread.status === 'ok' && thread.value !== previous) setPrevious(thread.value)
  const heading = useRef<HTMLHeadingElement>(null)
  const loaded = thread.status === 'ok'
  // The Delete button disappears with its comment, so focus goes to the heading once the thread is back.
  const focusAfterDelete = useRef(false)

  // What the reply form holds, so a 401 on a delete keeps the typed reply too.
  const reply = useRef({ body: '', id: '' })
  const reportReply = useCallback((next: { body: string; id: string }) => {
    reply.current = next
  }, [])
  const keepTypedReply = () => {
    if (reply.current.body !== '') keepReply({ accession, threadId, ...reply.current })
  }
  const settled = thread.status !== 'loading'

  // One editor per thread: the id of the comment being edited, what it holds (for a 401), and a kept edit to restore.
  const { state: session } = useSession()
  const signedIn = session.status === 'signedIn'
  const [editing, setEditing] = useState<string>()
  const [editLost, setEditLost] = useState(false)
  const [restoredEdit, setRestoredEdit] = useState<{ body: string; baseRevision: number }>()
  const edit = useRef<{ commentId: string; body: string; baseRevision: number }>(undefined)
  const reportEdit = useCallback((next: { commentId: string; body: string; baseRevision: number }) => {
    edit.current = next
  }, [])
  const keepOpenEdit = () => {
    if (editing !== undefined && edit.current?.commentId === editing) keepEdit({ accession, threadId, ...edit.current })
  }
  const keepTyped = () => {
    keepTypedReply()
    keepOpenEdit()
  }
  const restored = useRef(false)

  useEffect(() => {
    if (loaded && focusHeading) {
      heading.current?.focus()
      onFocused()
    } else if (loaded && focusAfterDelete.current) {
      heading.current?.focus()
    }
    // Whatever the refetch answered, the intent is spent: a later refetch must not take focus from the reply box.
    if (settled) focusAfterDelete.current = false
  }, [loaded, settled, focusHeading, onFocused])

  const close = (
    <button type="button" onClick={onClose}>
      Close
    </button>
  )

  const value = thread.status === 'ok' ? thread.value : previous
  // The edited comment is gone, hidden or no longer the viewer's (a failed save, a moderator): close the editor.
  if (thread.status === 'ok' && editing !== undefined) {
    const target = thread.value.comments.find((c) => c.id === editing)
    if (target?.status !== 'visible' || !target.mine) {
      setEditing(undefined)
      setRestoredEdit(undefined)
      setEditLost(true)
    }
  }
  // Back from a forced sign-in: the kept edit reopens. A guard, because take removes it and StrictMode runs effects twice.
  useEffect(() => {
    if (!signedIn || value === undefined || restored.current) return
    restored.current = true
    const kept = takeEdit(accession, threadId)
    const target = kept && value.comments.find((c) => c.id === kept.commentId)
    if (kept && target?.status === 'visible' && target.mine) {
      // eslint-disable-next-line react-hooks/set-state-in-effect -- a one-off restore from sessionStorage, see above
      setEditing(kept.commentId)
      setRestoredEdit({ body: kept.body, baseRevision: kept.baseRevision })
    }
  }, [signedIn, value, accession, threadId])
  if (thread.status === 'loading' && value === undefined) return <p role="status">Loading the thread…</p>
  let retryAlert = null
  if (thread.status === 'error') {
    const status = thread.error instanceof ApiFailure ? thread.error.status : undefined
    if (status === 404 || status === 410) {
      return (
        <div>
          <p role="status">{status === 404 ? 'This thread does not exist.' : 'This thread has been removed.'}</p>
          {close}
        </div>
      )
    }
    const failure = (
      <div role="alert">
        <p>Could not load the thread.</p>
        <button type="button" onClick={thread.retry}>
          Retry
        </button>{' '}
        {close}
      </div>
    )
    // A refetch after a write failed: keep what is on screen (and any typed reply) under a small alert.
    if (value === undefined) return failure
    retryAlert = failure
  }
  if (value === undefined) return null
  const region = { refName: value.sequence, start: value.start, end: value.end }
  const permalink = `/t/${value.id}`
  if (value.assembly !== accession) {
    return (
      <div>
        <p>This thread is on another genome.</p>
        <p>
          <Link to={permalink}>Open it there</Link>
        </p>
        {close}
      </div>
    )
  }
  return (
    <div className="thread" aria-busy={thread.status === 'loading'}>
      {retryAlert}
      {editLost && (
        <div role="alert" className="form-alert">
          The comment you were editing can no longer be edited.
        </div>
      )}
      <h4 ref={heading} tabIndex={-1}>
        {value.feature_context ? value.feature_context.label : `Comment on ${displayLocation(region)}`}
      </h4>
      <p className="thread-location">{displayLocation(region)}</p>
      <p>
        <button
          type="button"
          onClick={() => {
            onShow(paddedRegion(region))
          }}
        >
          Show in view
        </button>{' '}
        <Link to={permalink}>Permalink</Link> {close}
      </p>
      {value.comments.map((c) => (
        <CommentItem
          key={c.id}
          comment={c}
          onDeleted={() => {
            focusAfterDelete.current = true
          }}
          onUnauthorized={keepTyped}
          editing={editing === c.id}
          canEdit={editing === undefined}
          threadStatus={thread.status}
          onEdit={() => {
            setRestoredEdit(undefined)
            setEditLost(false)
            setEditing(c.id)
          }}
          onEditDone={() => {
            edit.current = undefined
            setRestoredEdit(undefined)
            setEditing(undefined)
          }}
          initialEdit={editing === c.id ? restoredEdit : undefined}
          reportEdit={reportEdit}
        />
      ))}
      <ReplyForm
        threadId={value.id}
        accession={accession}
        threadStatus={thread.status}
        report={reportReply}
        onUnauthorized={keepOpenEdit}
      />
    </div>
  )
}
