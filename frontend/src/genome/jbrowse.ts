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

interface AssemblyLike {
  regions?: { refName: string; end: number }[]
  getCanonicalRefName2(refName: string): string
}

/**
 * Moves the view to a region (0-based, half-open), clamped to the sequence: JBrowse refuses a region that runs past
 * the sequence's end (e.g. a padded thread span near the end). Works across sequences: `navToLocations` replaces the
 * displayed region, where `navTo` only searches the sequence already shown. It settles asynchronously; a failing
 * navigation is ignored.
 */
export function navigateTo(state: ViewState, region: { refName: string; start: number; end: number }): void {
  const s = state as {
    session?: {
      view?: {
        assemblyNames?: string[]
        navToLocations(regions: (typeof region & { assemblyName?: string })[], assemblyName?: string): Promise<void>
      }
    }
    assemblyManager?: { get(name: string): AssemblyLike | undefined }
  }
  const view = s.session?.view
  if (!view) return
  const name = view.assemblyNames?.[0]
  const assembly = name === undefined ? undefined : s.assemblyManager?.get(name)
  const canonical = assembly?.getCanonicalRefName2(region.refName) ?? region.refName
  const length = assembly?.regions?.find((r) => r.refName === canonical)?.end
  const start = Math.max(0, region.start)
  const end = length === undefined ? region.end : Math.min(region.end, length)
  const target = { refName: canonical, start: Math.min(start, end - 1), end, assemblyName: name }
  try {
    view.navToLocations([target], name).catch(() => {
      // an unloaded assembly or an unknown reference name: the click does nothing
    })
  } catch {
    // the same, thrown before the promise
  }
}

/**
 * Whether a DOM node is inside the drawn area of the track `trackId` of this state's view (JBrowse 4.3.0 marks each
 * track's container with `data-testid="trackRenderingContainer-<viewId>-<trackId>"`).
 */
export function isInTrack(target: EventTarget | null, state: ViewState, trackId: string): boolean {
  const viewId = (state as { session?: { view?: { id?: string } } }).session?.view?.id
  if (viewId === undefined || !(target instanceof Element)) return false
  const container = target.closest('[data-testid^="trackRenderingContainer-"]')
  return container?.getAttribute('data-testid') === `trackRenderingContainer-${viewId}-${trackId}`
}

/** The drawn-tracks container of a view that holds a DOM node (JBrowse 4.3.0's `data-testid="tracksContainer"`). */
export function tracksContainerOf(target: EventTarget | null): Element | null {
  return target instanceof Element ? target.closest('[data-testid="tracksContainer"]') : null
}
