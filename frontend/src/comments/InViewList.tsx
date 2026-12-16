import type { Region } from '../genome/location'
import { ThreadSummaryItem } from './ThreadSummaryItem'
import { useMarkersInView } from './useMarkersInView'

/** The comments in the visible region. Also the keyboard and screen-reader path to the canvas-only markers. */
export function InViewList({
  accession,
  region,
  onOpen,
}: {
  accession: string
  region: Region
  onOpen: (threadId: string) => void
}) {
  const markers = useMarkersInView(accession, region)
  // Only the first load shows a loading text. Later the last answer stays (busy) until the next one arrives, so the
  // list doesn't jump and a focused item keeps its focus when it is still in view.
  const busy = markers.status === 'loading'
  if (busy && markers.previous === undefined) return <p role="status">Loading comments in view…</p>
  if (markers.status === 'error') {
    return (
      <div role="alert">
        <p>Could not load the comments in view.</p>
        <button type="button" onClick={markers.retry}>
          Retry
        </button>
      </div>
    )
  }
  const { threads, bins } = markers.status === 'ok' ? markers.value : (markers.previous ?? { threads: [], bins: [] })
  if (threads.length === 0 && bins.length > 0) {
    const total = bins.reduce((sum, b) => sum + b.count, 0)
    return <p role="status">{String(total)} comments in view. Zoom in to list them.</p>
  }
  if (threads.length === 0) return <p className="muted">No comments in view.</p>
  return (
    <ul className="in-view-list" aria-label="Comments in view" aria-busy={busy}>
      {threads.map((t) => (
        <ThreadSummaryItem key={t.id} thread={t} onOpen={onOpen} />
      ))}
    </ul>
  )
}
