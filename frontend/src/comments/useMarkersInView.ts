import { useCallback, useState } from 'react'
import { useApi } from '../api/ApiContext'
import type { Markers } from '../api/comments'
import type { Region } from '../genome/location'
import { useAsync, type AsyncState } from '../genome/useAsync'

/**
 * One markers request per settled region; the previous one is aborted when the region changes or on unmount.
 * While a newer region loads, `previous` holds the last answer, so the list can stay on screen instead of flashing.
 */
export function useMarkersInView(
  accession: string,
  region: Region,
): AsyncState<Markers> & { retry: () => void; previous: Markers | undefined } {
  const { comments } = useApi()
  const { refName, start, end } = region
  const load = useCallback(
    (signal: AbortSignal): Promise<Markers> => comments.getMarkers(accession, refName, start, end, signal),
    [comments, accession, refName, start, end],
  )
  const state = useAsync(load)
  // The last answer that arrived, kept as derived state (updated during render, as React allows).
  const [previous, setPrevious] = useState<Markers>()
  if (state.status === 'ok' && state.value !== previous) setPrevious(state.value)
  return { ...state, previous: state.status === 'ok' ? state.value : previous }
}
