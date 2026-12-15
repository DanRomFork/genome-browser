/* eslint-disable react-refresh/only-export-components -- a test helper file: one component and fixtures */
import { useState, type ReactNode } from 'react'
import { vi } from 'vitest'
import { CommentsProvider } from '../../src/comments/CommentsContext'
import { SummaryCache } from '../../src/comments/markers'
import { COMMENTS_TRACK_ID } from '../../src/genome/viewOptions'

/**
 * The part of a JBrowse view state that reloadTrack reads: one comments track with one display. `reload` records
 * each reload of that display.
 */
export function fakeViewState(reload = vi.fn()) {
  return { session: { view: { tracks: [{ configuration: { trackId: COMMENTS_TRACK_ID }, displays: [{ reload }] }] } } }
}

/** CommentsProvider with a fake view state and an empty summary cache, for tests that do not look at either. */
export function TestCommentsProvider({ accession, children }: { accession: string; children: ReactNode }) {
  const [viewState] = useState(() => fakeViewState())
  const [summaries] = useState(() => new SummaryCache())
  return (
    <CommentsProvider accession={accession} viewState={viewState} summaries={summaries}>
      {children}
    </CommentsProvider>
  )
}
