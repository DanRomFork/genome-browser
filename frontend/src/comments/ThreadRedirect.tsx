import { useCallback, useEffect } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useApi } from '../api/ApiContext'
import { ApiFailure } from '../api/errors'
import { formatLocation, paddedRegion } from '../genome/location'
import { useAsync } from '../genome/useAsync'
import { isThreadId } from './markers'

/** The share link `/t/{id}`: opens the genome view on the thread's span with the thread open. */
export default function ThreadRedirect() {
  const { threadId = '' } = useParams()
  const { comments } = useApi()
  const navigate = useNavigate()
  const valid = isThreadId(threadId)
  const load = useCallback(
    (signal: AbortSignal) =>
      valid
        ? comments.getThread(threadId, signal)
        : Promise.reject(new ApiFailure(404, 'Not a thread id', 'not_found')),
    [comments, threadId, valid],
  )
  const thread = useAsync(load)
  const loaded = thread.status === 'ok' ? thread.value : undefined

  useEffect(() => {
    if (!loaded) return
    const loc = formatLocation(paddedRegion({ refName: loaded.sequence, start: loaded.start, end: loaded.end }))
    const params = new URLSearchParams({ assembly: loaded.assembly, loc, thread: loaded.id })
    void navigate(`/?${params.toString()}`, { replace: true })
  }, [loaded, navigate])

  if (!valid || thread.status === 'error') {
    // A malformed id is shown as not found at once, without a loading flash (and no request is made).
    const status = !valid
      ? 404
      : thread.status === 'error' && thread.error instanceof ApiFailure
        ? thread.error.status
        : undefined
    if (status === 404 || status === 410) {
      return (
        <>
          <title>Thread not found · Genome Browser</title>
          <h2>{status === 404 ? 'This thread does not exist.' : 'This thread has been removed.'}</h2>
          <p>
            <Link to="/">Back to the genome view</Link>
          </p>
        </>
      )
    }
    return (
      <>
        <title>Thread · Genome Browser</title>
        <div role="alert">
          <p>Could not load the thread.</p>
          <button type="button" onClick={thread.retry}>
            Retry
          </button>
        </div>
      </>
    )
  }
  return (
    <>
      <title>Opening thread · Genome Browser</title>
      <p role="status">Opening the thread…</p>
    </>
  )
}
