import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useApi } from '../api/ApiContext'
import type { Assembly, JBrowseConfig } from '../api/catalog'
import type { CommentsApi } from '../api/comments'
import type { CommentsBridge } from '../comments/bridge'
import { markerFeatures, SummaryCache } from '../comments/markers'
import { createCommentsPlugin } from './commentsPlugin'
import { debounceLocation, type LocationDebouncer } from './debounceLocation'
import { LinearGenomeView, releaseAdapters, useViewState, visibleLocation, type ViewState } from './jbrowse'
import { parseLocation, type Region } from './location'
import { viewOptions } from './viewOptions'

function commentsBridge(assembly: Assembly, comments: CommentsApi, summaries: SummaryCache): CommentsBridge {
  return {
    sequenceNames: () => assembly.sequences.map((s) => s.name),
    async markers(region) {
      const result = await comments.getMarkers(assembly.accession, region.refName, region.start, region.end)
      summaries.setAll(result)
      return markerFeatures(result, region)
    },
    // The panel (F3.3a) and the create flows (F3.4 onwards) fill in the rest.
    openThread: () => undefined,
    hover: () => undefined,
    startDraft: () => undefined,
    annotationSetOfTrack: () => undefined,
    contextPoint: () => undefined,
    clearContextPoint: () => undefined,
  }
}

/** The lazy chunk. `initialLocation` is read once; the view owns its location afterwards. */
export default function GenomeView({
  assembly,
  config,
  initialLocation,
  onLocationChange,
}: {
  assembly: Assembly
  config: JBrowseConfig
  initialLocation: Region
  onLocationChange?: (r: Region) => void
}) {
  // JBrowse reads onChange once, at creation, so it goes through refs to see the current props and state.
  const callback = useRef(onLocationChange)
  const stateRef = useRef<ViewState>(undefined)
  const debouncer = useRef<LocationDebouncer | undefined>(undefined)
  const { comments } = useApi()
  const [summaries] = useState(() => new SummaryCache())
  // JBrowse builds plugins once, so the plugin reads the current bridge through setBridge.
  const [commentsPlugin] = useState(() => {
    const created = createCommentsPlugin()
    created.setBridge(commentsBridge(assembly, comments, summaries))
    return created
  })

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
    plugins: [commentsPlugin.plugin],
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
  // The bridge is set in a layout effect (before any child effect can start a request) and again at creation.
  useLayoutEffect(() => {
    commentsPlugin.setBridge(commentsBridge(assembly, comments, summaries))
  })
  // JBrowse never frees adapters: drop the bridge and the cached adapters, which keep this whole view state alive.
  useEffect(
    () => () => {
      commentsPlugin.setBridge(undefined)
      releaseAdapters(viewState)
    },
    [commentsPlugin, viewState],
  )
  return <LinearGenomeView viewState={viewState} />
}
