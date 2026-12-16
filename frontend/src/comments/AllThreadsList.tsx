import { useCallback, useEffect, useRef, useState } from 'react'
import { waitText } from '../account/messages'
import { useApi } from '../api/ApiContext'
import type { ThreadPage, ThreadSummary } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { useAsync } from '../genome/useAsync'
import { ThreadSummaryItem } from './ThreadSummaryItem'

interface More {
  /** The first page these pages follow; a reloaded first page makes them stale. */
  base: ThreadPage
  threads: ThreadSummary[]
  cursor: string | undefined
  status: 'idle' | 'loading' | 'error'
  /** What a polite live region says: the last page loaded, or why the last attempt failed. */
  message: string
}

const RESTARTED = 'The list changed while you were reading it. Showing it from the start.'

/** Every visible thread on the genome, newest activity first, 50 a page. */
export function AllThreadsList({ accession, onOpen }: { accession: string; onOpen: (threadId: string) => void }) {
  const { comments } = useApi()
  const load = useCallback((signal: AbortSignal) => comments.listThreads(accession, {}, signal), [comments, accession])
  // No refetch key: a draft or an open thread replaces this list, so it loads fresh each time it is shown.
  const first = useAsync(load)
  const base = first.status === 'ok' ? first.value : undefined
  const [more, setMore] = useState<More>()
  const [notice, setNotice] = useState('')
  const inFlight = useRef(false)
  const controller = useRef<AbortController>(undefined)
  const loadButton = useRef<HTMLButtonElement>(null)
  const status = useRef<HTMLParagraphElement>(null)
  const alert = useRef<HTMLDivElement>(null)

  // Drops a page request that is still running when the list is unmounted or restarted from the first page.
  useEffect(
    () => () => {
      controller.current?.abort()
      inFlight.current = false
    },
    [base],
  )

  const failed = more?.status === 'error'
  useEffect(() => {
    if (failed) alert.current?.focus()
  }, [failed])

  if (first.status === 'loading') {
    return (
      <>
        {notice !== '' && <p role="status">{notice}</p>}
        <p role="status">Loading comments…</p>
      </>
    )
  }
  if (first.status === 'error' || base === undefined) {
    return (
      <div role="alert">
        <p>Could not load the comments.</p>
        <button type="button" onClick={first.retry}>
          Retry
        </button>
      </div>
    )
  }

  const current: More =
    more?.base === base ? more : { base, threads: [], cursor: base.next_cursor, status: 'idle', message: '' }
  const loadMore = () => {
    const cursor = current.cursor
    // aria-disabled instead of disabled keeps keyboard focus on the button while a page loads.
    if (inFlight.current || cursor === undefined) return
    inFlight.current = true
    const ctl = new AbortController()
    controller.current = ctl
    setNotice('')
    setMore({ ...current, status: 'loading', message: '' })
    comments.listThreads(accession, { cursor }, ctl.signal).then(
      (page) => {
        if (ctl.signal.aborted) return
        inFlight.current = false
        const n = page.threads.length
        const added = `Loaded ${String(n)} more ${n === 1 ? 'comment' : 'comments'}.`
        if (page.next_cursor === undefined && document.activeElement === loadButton.current) status.current?.focus()
        setMore({
          base,
          threads: [...current.threads, ...page.threads],
          cursor: page.next_cursor,
          status: 'idle',
          message: page.next_cursor === undefined ? `${added} All comments loaded.` : added,
        })
      },
      (error: unknown) => {
        if (ctl.signal.aborted) return
        inFlight.current = false
        const code = error instanceof ApiFailure ? error.status : undefined
        if (code === 400 || code === 404) {
          // The cursor is bad or expired: retrying it would fail again.
          setNotice(RESTARTED)
          first.retry()
          return
        }
        const message =
          error instanceof ApiFailure && error.status === 429
            ? `Too many requests. Try again in ${waitText(error.retryAfter)}.`
            : 'Could not load more comments.'
        setMore({ ...current, status: 'error', message })
      },
    )
  }

  // A defensive guard: the keyset on (last_activity_at, id) should not repeat a thread, but a repeat would break the keys.
  // The real trade-off runs the other way: a thread not yet seen that gets a reply while the reader pages jumps before
  // the cursor and is skipped until the list is shown again.
  const threads = [...new Map([...base.threads, ...current.threads].map((t) => [t.id, t])).values()]
  const loading = current.status === 'loading'
  return (
    <>
      {notice !== '' && <p role="status">{notice}</p>}
      {threads.length === 0 ? (
        <p className="muted">No comments on this genome yet.</p>
      ) : (
        <ul className="in-view-list" aria-label="All comments on this genome" aria-busy={loading}>
          {threads.map((t) => (
            <ThreadSummaryItem key={t.id} thread={t} detailed onOpen={onOpen} />
          ))}
        </ul>
      )}
      <p role="status" ref={status} tabIndex={-1} className="visually-hidden">
        {current.status === 'error' ? '' : current.message}
      </p>
      {current.status === 'error' && (
        <div role="alert" ref={alert} tabIndex={-1}>
          <p>{current.message}</p>
        </div>
      )}
      {current.cursor !== undefined && (
        <button type="button" ref={loadButton} aria-disabled={loading} onClick={loadMore}>
          {loading ? 'Loading…' : current.status === 'error' ? 'Retry' : 'Load more'}
        </button>
      )}
    </>
  )
}
