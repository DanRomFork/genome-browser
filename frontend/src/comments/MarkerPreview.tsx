import { useEffect, useState, type RefObject } from 'react'
import type { ThreadSummary } from '../api/comments'

const OFFSET = 14
/** The preview's largest box: `max-width: 18rem` plus padding and border (app.css), and about five lines high. */
const BOX_WIDTH = 310
const BOX_HEIGHT = 130

/**
 * The hover preview of a thread marker, next to the pointer and kept inside the window. All text is rendered as plain
 * text nodes. A visual aid only: the canvas markers can't be described to assistive technology, so the in-view list
 * is the keyboard and screen-reader path.
 */
export function MarkerPreview({ summary, x, y }: { summary: ThreadSummary | undefined; x: number; y: number }) {
  if (summary === undefined) return null
  const { innerWidth, innerHeight } = window
  const horizontal =
    x + OFFSET + BOX_WIDTH > innerWidth
      ? { right: Math.max(0, Math.min(innerWidth - x + OFFSET, innerWidth - BOX_WIDTH)) }
      : { left: x + OFFSET }
  const vertical =
    y + OFFSET + BOX_HEIGHT > innerHeight ? { bottom: Math.max(0, innerHeight - y + OFFSET) } : { top: y + OFFSET }
  return (
    <div role="tooltip" className="marker-preview" style={{ ...horizontal, ...vertical }}>
      {summary.feature_label !== undefined && <span className="in-view-label">{summary.feature_label}</span>}
      <span className="marker-preview-text">{summary.preview}</span>
      <span className="in-view-meta">
        <span className={summary.author.deleted ? 'comment-author muted' : 'comment-author'}>
          {summary.author.display_name}
        </span>
        {' · '}
        {summary.comment_count === 1 ? '1 comment' : `${String(summary.comment_count)} comments`}
      </span>
    </div>
  )
}

/**
 * Follows the pointer over `area` while a marker is hovered and draws its preview. The pointer position lives here, so
 * pointer moves re-render only the preview. The preview appears with the first move after the hover starts.
 * `onLeave` is called when the pointer moves off the marker track (`inTrack` false: JBrowse doesn't always report
 * leaving a marker, e.g. on a quick move up), leaves `area`, or the wheel scrolls or zooms the view under it.
 */
export function MarkerHover({
  area,
  summary,
  inTrack,
  onLeave,
}: {
  area: RefObject<HTMLElement | null>
  summary: ThreadSummary | undefined
  inTrack: (target: EventTarget | null) => boolean
  onLeave: () => void
}) {
  const [pointer, setPointer] = useState<{ x: number; y: number }>()
  useEffect(() => {
    const el = area.current
    if (!el) return
    const move = (e: PointerEvent) => {
      if (inTrack(e.target)) setPointer({ x: e.clientX, y: e.clientY })
      else onLeave()
    }
    el.addEventListener('pointermove', move)
    el.addEventListener('pointerleave', onLeave)
    el.addEventListener('wheel', onLeave, { passive: true })
    return () => {
      el.removeEventListener('pointermove', move)
      el.removeEventListener('pointerleave', onLeave)
      el.removeEventListener('wheel', onLeave)
    }
  }, [area, inTrack, onLeave])
  if (!pointer) return null
  return <MarkerPreview summary={summary} x={pointer.x} y={pointer.y} />
}
