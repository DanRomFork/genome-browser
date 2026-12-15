import { useCallback, useEffect, useRef } from 'react'
import { Link } from 'react-router'
import { useApi } from '../api/ApiContext'
import { ApiFailure } from '../api/errors'
import { displayLocation, paddedRegion, type Region } from '../genome/location'
import { useAsync } from '../genome/useAsync'
import { CommentItem } from './CommentItem'
import { useComments } from './CommentsContext'
import { isThreadId } from './markers'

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
  const heading = useRef<HTMLHeadingElement>(null)
  const loaded = thread.status === 'ok'

  useEffect(() => {
    if (loaded && focusHeading) {
      heading.current?.focus()
      onFocused()
    }
  }, [loaded, focusHeading, onFocused])

  const close = (
    <button type="button" onClick={onClose}>
      Close
    </button>
  )

  if (thread.status === 'loading') return <p role="status">Loading the thread…</p>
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
    return (
      <div role="alert">
        <p>Could not load the thread.</p>
        <button type="button" onClick={thread.retry}>
          Retry
        </button>{' '}
        {close}
      </div>
    )
  }

  const value = thread.value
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
    <div className="thread">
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
        <CommentItem key={c.id} comment={c} />
      ))}
    </div>
  )
}
