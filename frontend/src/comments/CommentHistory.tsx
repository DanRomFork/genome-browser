import { useCallback, useEffect, useId, useState } from 'react'
import { useApi } from '../api/ApiContext'
import type { Comment, CommentRevision } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { useAsync } from '../genome/useAsync'
import { useComments } from './CommentsContext'
import { formatTime } from './formatTime'
import { Markdown } from './Markdown'

/** The versions of an edited comment, as an inline disclosure under its body. */
export function CommentHistory({ comment }: { comment: Comment }) {
  const [open, setOpen] = useState(false)
  const panel = useId()
  const count = comment.revision ?? 1
  return (
    <div className="comment-history">
      <button
        type="button"
        aria-expanded={open}
        aria-controls={panel}
        onClick={() => {
          setOpen((o) => !o)
        }}
      >
        {open ? 'Hide history' : `Show history (${String(count)} versions)`}
      </button>
      <section id={panel} aria-label="Edit history" hidden={!open}>
        {open && <Versions commentId={comment.id} revision={count} />}
      </section>
    </div>
  )
}

function Versions({ commentId, revision }: { commentId: string; revision: number }) {
  const { comments } = useApi()
  const { refresh } = useComments()
  const load = useCallback(
    (signal: AbortSignal) => comments.listCommentRevisions(commentId, signal),
    [comments, commentId],
  )
  // A new revision (after an edit) fetches again.
  const result = useAsync(load, revision)
  // The last versions that arrived: shown while a refetch (after an edit) is under way.
  const [previous, setPrevious] = useState<CommentRevision[]>()
  if (result.status === 'ok' && result.value !== previous) setPrevious(result.value)
  const versions = result.status === 'ok' ? result.value : previous
  const status = result.status === 'error' && result.error instanceof ApiFailure ? result.error.status : undefined
  const gone = status === 404 || status === 410
  useEffect(() => {
    if (gone) refresh()
  }, [gone, refresh])

  if (result.status === 'loading' && versions === undefined) return <p role="status">Loading the history…</p>
  if (result.status === 'error') {
    if (gone) return <p role="status">This comment has been removed.</p>
    return (
      <div role="alert">
        <p>Could not load the history.</p>
        <button type="button" onClick={result.retry}>
          Retry
        </button>
      </div>
    )
  }
  if (versions === undefined) return null
  return (
    <ol className="comment-revisions" aria-busy={result.status === 'loading'}>
      {versions.map((r: CommentRevision, i: number) => (
        <li key={r.revision}>
          <p className="muted">
            Version {r.revision}
            {i === versions.length - 1 ? ' (current)' : ''}{' '}
            <time dateTime={r.created_at}>{formatTime(r.created_at)}</time>
          </p>
          <div className="comment-body">
            <Markdown text={r.body} />
          </div>
        </li>
      ))}
    </ol>
  )
}
