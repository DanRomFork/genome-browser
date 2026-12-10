import { useEffect, useRef } from 'react'
import type { JBrowseConfig } from '../api/catalog'
import { debounceLocation, type LocationDebouncer } from './debounceLocation'
import { LinearGenomeView, useViewState, visibleLocation, type ViewState } from './jbrowse'
import { parseLocation, type Region } from './location'
import { viewOptions } from './viewOptions'

/** The lazy chunk. `initialLocation` is read once; the view owns its location afterwards. */
export default function GenomeView({
  config,
  initialLocation,
  onLocationChange,
}: {
  config: JBrowseConfig
  initialLocation: Region
  onLocationChange?: (r: Region) => void
}) {
  // JBrowse reads onChange once, at creation, so it goes through refs to see the current props and state.
  const callback = useRef(onLocationChange)
  const stateRef = useRef<ViewState>(undefined)
  const debouncer = useRef<LocationDebouncer | undefined>(undefined)

  useEffect(() => {
    const d = debounceLocation((text) => {
      const region = parseLocation(text)
      if (region) callback.current?.(region)
    })
    debouncer.current = d
    return () => {
      d.cancel()
      debouncer.current = undefined
    }
  }, [])

  const viewState = useViewState({
    ...viewOptions(config, initialLocation),
    onChange: () => {
      if (stateRef.current === undefined) return // a patch during creation
      const text = visibleLocation(stateRef.current)
      if (text !== undefined) debouncer.current?.push(text)
    },
  })
  useEffect(() => {
    callback.current = onLocationChange
    stateRef.current = viewState
  })
  return <LinearGenomeView viewState={viewState} />
}
