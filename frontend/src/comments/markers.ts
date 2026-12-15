import type { Markers, ThreadSummary } from '../api/comments'
import type { Region } from '../genome/location'
import type { MarkerFeature } from './bridge'

const THREAD_PREFIX = 'thread:'
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const BIN_ID = /^bin:(.+):(\d+):(\d+)$/

export function isThreadId(id: string): boolean {
  return UUID.test(id)
}

export type MarkerId =
  { kind: 'thread'; threadId: string } | { kind: 'bin'; refName: string; start: number; end: number }

export function markerId(id: MarkerId): string {
  return id.kind === 'thread'
    ? `${THREAD_PREFIX}${id.threadId}`
    : `bin:${id.refName}:${String(id.start)}:${String(id.end)}`
}

export function parseMarkerId(id: string): MarkerId | undefined {
  if (id.startsWith(THREAD_PREFIX)) {
    const threadId = id.slice(THREAD_PREFIX.length)
    return UUID.test(threadId) ? { kind: 'thread', threadId } : undefined
  }
  const match = BIN_ID.exec(id)
  if (!match) return undefined
  const [, refName, startText, endText] = match as unknown as [string, string, string, string]
  const start = Number(startText)
  const end = Number(endText)
  return Number.isSafeInteger(start) && Number.isSafeInteger(end) ? { kind: 'bin', refName, start, end } : undefined
}

/**
 * Features come from the server's threads (up to 500) or, when more overlap, its bins; never both.
 * `refName` is the requested region's, so features match the name JBrowse asked for even when the
 * request used an alias. The preview and author stay out of the features (see SummaryCache).
 */
export function markerFeatures(markers: Markers, region: Region): MarkerFeature[] {
  if (markers.threads.length > 0) {
    return markers.threads.map((t) => ({
      kind: 'thread',
      uniqueId: markerId({ kind: 'thread', threadId: t.id }),
      threadId: t.id,
      refName: region.refName,
      start: t.start,
      end: t.end,
      ...(t.feature_label === undefined ? {} : { label: t.feature_label }),
      commentCount: t.comment_count,
    }))
  }
  return markers.bins.map((b) => ({
    kind: 'bin',
    uniqueId: markerId({ kind: 'bin', refName: region.refName, start: b.start, end: b.end }),
    refName: region.refName,
    start: b.start,
    end: b.end,
    count: b.count,
  }))
}

/** "1 comment", "3 comments"; a bin reads "120 comments in this bin". */
export function markerCountText(feature: MarkerFeature): string {
  if (feature.kind === 'bin')
    return `${String(feature.count)} ${feature.count === 1 ? 'comment' : 'comments'} in this bin`
  return `${String(feature.commentCount)} ${feature.commentCount === 1 ? 'comment' : 'comments'}`
}

export const SUMMARY_CACHE_LIMIT = 5000

/**
 * Thread id to its summary, for the hover preview. User text lives here and is rendered by our own
 * React code, never put into a JBrowse feature. The oldest entry is evicted first.
 */
export class SummaryCache {
  private readonly entries = new Map<string, ThreadSummary>()

  constructor(private readonly limit = SUMMARY_CACHE_LIMIT) {}

  get size(): number {
    return this.entries.size
  }

  get(threadId: string): ThreadSummary | undefined {
    return this.entries.get(threadId)
  }

  set(summary: ThreadSummary): void {
    this.entries.delete(summary.id)
    this.entries.set(summary.id, summary)
    while (this.entries.size > this.limit) {
      const oldest = this.entries.keys().next()
      if (oldest.done) break
      this.entries.delete(oldest.value)
    }
  }

  setAll(markers: Markers): void {
    markers.threads.forEach((t) => {
      this.set(t)
    })
  }

  clear(): void {
    this.entries.clear()
  }
}
