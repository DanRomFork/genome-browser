import { freeAdapterResources } from '@jbrowse/core/data_adapters/dataAdapterCache'
import * as jbrowse from '@jbrowse/react-linear-genome-view2'
import type { ComponentType } from 'react'
import type { ViewOptions } from './viewOptions'

// The inferred types of these two JBrowse exports (generated MST model types) lint as error-typed values under
// typescript-eslint strict-type-checked (no-unsafe-assignment), so they are cast once to the narrow shape used here.
/** Opaque JBrowse view state. */
export type ViewState = unknown
/** `onChange` is called after every state patch; JBrowse reads it once, when the state is created. */
export const useViewState = jbrowse.useCreateViewState as unknown as (
  options: ViewOptions & { onChange?: () => void; plugins?: (new () => unknown)[] },
) => ViewState
export const LinearGenomeView = jbrowse.JBrowseLinearGenomeView as unknown as ComponentType<{ viewState: ViewState }>

/**
 * The visible location as JBrowse's location box shows it (`ref:start..end`, 1-based), or undefined unless exactly one
 * region is displayed. JBrowse joins several regions with spaces, so a reference name containing a space (legal in a
 * generic FASTA, absent from NCBI RefSeq) also reads as several regions and the URL is not updated for it.
 */
export function visibleLocation(state: ViewState): string | undefined {
  const text = (state as { session?: { view?: { visibleLocStrings?: unknown } } }).session?.view?.visibleLocStrings
  if (typeof text !== 'string') return undefined
  const trimmed = text.trim()
  return trimmed === '' || /\s/.test(trimmed) ? undefined : trimmed
}

interface TrackModel {
  configuration: { trackId: string }
  displays: { reload(): Promise<void> }[]
}

/** Refetches a track's blocks, for example the comment markers after a write. */
export function reloadTrack(state: ViewState, trackId: string): void {
  const tracks = (state as { session?: { view?: { tracks?: TrackModel[] } } }).session?.view?.tracks ?? []
  for (const track of tracks) {
    if (track.configuration.trackId === trackId) for (const display of track.displays) void display.reload()
  }
}

/**
 * JBrowse keeps adapter instances in a module-level cache that nothing empties, and each one holds its plugin manager
 * and so the whole view state. Releasing every track's session id drops the entries of this view (a later request
 * simply recreates them, as after a StrictMode remount).
 */
export function releaseAdapters(state: ViewState): void {
  const tracks = (state as { session?: { view?: { tracks?: { rpcSessionId: string }[] } } }).session?.view?.tracks ?? []
  for (const track of tracks) void freeAdapterResources({ sessionId: track.rpcSessionId })
}
