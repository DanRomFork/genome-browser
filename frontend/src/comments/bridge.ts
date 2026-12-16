import type { FeaturePart } from '../api/comments'
import type { Region } from '../genome/location'

/**
 * What a marker carries into JBrowse. Only ids, spans, the server-computed label and counts:
 * no comment text, author or preview (D39). Coordinates are 0-based, half-open.
 */
export type MarkerFeature =
  | {
      kind: 'thread'
      uniqueId: string
      threadId: string
      refName: string
      start: number
      end: number
      label?: string
      commentCount: number
    }
  | { kind: 'bin'; uniqueId: string; refName: string; start: number; end: number; count: number }

export interface FeatureClaim {
  annotationSetId: string
  featureId: string
  part: FeaturePart
}

export type DraftTarget =
  { kind: 'range'; region?: Region } | { kind: 'feature'; region: Region; claim: FeatureClaim; featureName?: string }

/** The only contract between the JBrowse plugin and React. */
export interface CommentsBridge {
  sequenceNames(): string[]
  /** Fetches the markers of a region and fills the summary cache. */
  markers(region: Region): Promise<MarkerFeature[]>
  openThread(threadId: string): void
  hover(threadId: string | undefined): void
  startDraft(target: DraftTarget): void
  annotationSetOfTrack(trackId: string): string | undefined
  /** x in pixels from the left of the tracks area, of the last mouse right-click on the tracks; cleared when the feature menu closes. */
  contextPoint(): number | undefined
  clearContextPoint(): void
}
