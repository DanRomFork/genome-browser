import type { ThreadSummary } from '../api/comments'
import { displayLocation } from '../genome/location'
import { formatTime } from './formatTime'

/** One row of a thread list. `detailed` adds the location and the last activity time (the all-comments list). */
export function ThreadSummaryItem({
  thread: t,
  detailed = false,
  onOpen,
}: {
  thread: ThreadSummary
  detailed?: boolean
  onOpen: (threadId: string) => void
}) {
  return (
    <li>
      <button
        type="button"
        onClick={() => {
          onOpen(t.id)
        }}
      >
        {t.feature_label !== undefined && <span className="in-view-label">{t.feature_label}</span>}
        <span className="in-view-preview">{t.preview}</span>
        <span className="in-view-meta">
          <span className={t.author.deleted ? 'comment-author muted' : 'comment-author'}>{t.author.display_name}</span>
          {' · '}
          {t.comment_count === 1 ? '1 comment' : `${String(t.comment_count)} comments`}
        </span>
        {detailed && (
          <span className="in-view-meta">
            {displayLocation({ refName: t.sequence, start: t.start, end: t.end })}
            {' · '}
            <time dateTime={t.last_activity_at}>{formatTime(t.last_activity_at)}</time>
          </span>
        )}
      </button>
    </li>
  )
}
