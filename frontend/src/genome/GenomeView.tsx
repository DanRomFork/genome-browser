import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useApi } from '../api/ApiContext'
import type { Assembly, JBrowseConfig } from '../api/catalog'
import type { CommentsApi } from '../api/comments'
import type { CommentsBridge, DraftTarget } from '../comments/bridge'
import { annotationSetOfTrack } from '../comments/annotationSets'
import { CommentsProvider, useComments } from '../comments/CommentsContext'
import { CommentsPanel } from '../comments/CommentsPanel'
import { MarkerHover } from '../comments/MarkerPreview'
import { markerFeatures, SummaryCache } from '../comments/markers'
import { createCommentsPlugin } from './commentsPlugin'
import { debounceLocation, type LocationDebouncer } from './debounceLocation'
import {
  isInTrack,
  tracksContainerOf,
  LinearGenomeView,
  navigateTo,
  releaseAdapters,
  useViewState,
  visibleLocation,
  type ViewState,
} from './jbrowse'
import { parseLocation, type Region } from './location'
import { COMMENTS_TRACK_ID, viewOptions } from './viewOptions'

interface ContextPoint {
  get(): number | undefined
  set(value: number | undefined): void
}

function commentsBridge(
  assembly: Assembly,
  comments: CommentsApi,
  summaries: SummaryCache,
  openThread: (id: string) => void,
  hover: (id: string | undefined) => void,
  context: ContextPoint,
  startDraft: (target: DraftTarget) => void = () => undefined,
): CommentsBridge {
  return {
    sequenceNames: () => assembly.sequences.map((s) => s.name),
    async markers(region) {
      const result = await comments.getMarkers(assembly.accession, region.refName, region.start, region.end)
      summaries.setAll(result)
      return markerFeatures(result, region)
    },
    // The panel (F3.3a) and the create flows (F3.4 onwards) fill in the rest.
    openThread,
    hover,
    startDraft,
    annotationSetOfTrack: (trackId) => annotationSetOfTrack(trackId, assembly.annotation_sets),
    contextPoint: () => context.get(),
    clearContextPoint: () => {
      context.set(undefined)
    },
  }
}

/**
 * Keeps the plugin's bridge current. It sits inside the provider, so the bridge can start drafts. A layout effect runs
 * before any child effect can start a request; the bridge is also set at creation, without drafts.
 */
function BridgeSync({
  plugin,
  assembly,
  summaries,
  openThread,
  hover,
  context,
}: {
  plugin: { setBridge(bridge: CommentsBridge | undefined): void }
  assembly: Assembly
  summaries: SummaryCache
  openThread: (id: string) => void
  hover: (id: string | undefined) => void
  context: ContextPoint
}): null {
  const { comments } = useApi()
  const { startDraft } = useComments()
  useLayoutEffect(() => {
    plugin.setBridge(commentsBridge(assembly, comments, summaries, openThread, hover, context, startDraft))
  })
  return null
}

/** The lazy chunk. `initialLocation` is read once; the view owns its location afterwards. */
export default function GenomeView({
  assembly,
  config,
  initialLocation,
  onLocationChange,
  thread,
  onOpenThread,
  onCloseThread,
  registerNavigate,
}: {
  assembly: Assembly
  config: JBrowseConfig
  registerNavigate?: (go: ((region: Region) => void) | undefined) => void
  initialLocation: Region
  onLocationChange?: (r: Region) => void
  /** The open thread (`?thread=`); opening and closing write the URL. */
  thread?: string
  onOpenThread?: (id: string) => void
  onCloseThread?: () => void
}) {
  // JBrowse reads onChange once, at creation, so it goes through refs to see the current props and state.
  const callback = useRef(onLocationChange)
  const stateRef = useRef<ViewState>(undefined)
  const debouncer = useRef<LocationDebouncer | undefined>(undefined)
  const { comments } = useApi()
  // A marker click moves focus to that thread's heading once it has loaded; opening from the URL does not. The request
  // names its thread, so it cannot fire for another thread later (Back or Forward after a failed load).
  const [focusFor, setFocusFor] = useState<string | undefined>()
  const openThread = (id: string) => {
    setFocusFor(id)
    onOpenThread?.(id)
  }
  const onFocused = useCallback(() => {
    setFocusFor(undefined)
  }, [])
  // The settled visible region: fed by the same debounce as the URL, and the key of the panel's in-view list.
  const [region, setRegion] = useState(initialLocation)
  const [summaries] = useState(() => new SummaryCache())
  // The hovered thread (from JBrowse, through the bridge). MarkerHover follows the pointer, so moves don't re-render
  // the view.
  const [hovered, setHovered] = useState<string | undefined>()
  const hover = useCallback((id: string | undefined) => {
    setHovered(id)
  }, [])
  const clearHover = useCallback(() => {
    setHovered(undefined)
  }, [])
  const workspace = useRef<HTMLDivElement>(null)
  // clientX of the last right-click on the tracks: JBrowse never stores where a feature was clicked.
  const [contextPoint] = useState<ContextPoint>(() => {
    let point: number | undefined
    return {
      get: () => point,
      set: (value) => {
        point = value
      },
    }
  })
  // JBrowse builds plugins once, so the plugin reads the current bridge through setBridge.
  const [commentsPlugin] = useState(() => {
    const created = createCommentsPlugin()
    created.setBridge(commentsBridge(assembly, comments, summaries, openThread, hover, contextPoint))
    return created
  })

  useEffect(() => {
    const d = debounceLocation((text) => {
      const region = parseLocation(text)
      if (region) {
        // Same values: keep the old object, so the view doesn't re-render for nothing.
        setRegion((prev) =>
          prev.refName === region.refName && prev.start === region.start && prev.end === region.end ? prev : region,
        )
        callback.current?.(region)
      }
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
  // JBrowse never frees adapters: drop the bridge and the cached adapters, which keep this whole view state alive.
  useEffect(
    () => () => {
      commentsPlugin.setBridge(undefined)
      releaseAdapters(viewState)
    },
    [commentsPlugin, viewState],
  )
  // Lets the page's chromosome list move the view; the view then reports the new location as for any move.
  useEffect(() => {
    registerNavigate?.((region) => {
      navigateTo(viewState, region)
    })
    return () => registerNavigate?.(undefined)
  }, [registerNavigate, viewState])
  const inCommentsTrack = useCallback(
    (target: EventTarget | null) => isInTrack(target, viewState, COMMENTS_TRACK_ID),
    [viewState],
  )
  return (
    <CommentsProvider accession={assembly.accession} viewState={viewState} summaries={summaries}>
      <BridgeSync
        plugin={commentsPlugin}
        assembly={assembly}
        summaries={summaries}
        openThread={openThread}
        hover={hover}
        context={contextPoint}
      />
      <div
        className="workspace"
        ref={workspace}
        onContextMenuCapture={(event) => {
          // Only a mouse right-click (or a Ctrl+click on macOS, which reports button 0 with ctrlKey) has real
          // coordinates; a keyboard-opened menu (Shift+F10, the Menu key) reports button 0 and synthetic ones, so it
          // records no point.
          const mouse = event.button === 2 || (event.button === 0 && event.ctrlKey)
          const container = mouse ? tracksContainerOf(event.target) : null
          contextPoint.set(container ? event.clientX - container.getBoundingClientRect().left : undefined)
        }}
      >
        <LinearGenomeView viewState={viewState} />
        {hovered !== undefined && (
          <MarkerHover
            key={hovered}
            area={workspace}
            summary={summaries.get(hovered)}
            inTrack={inCommentsTrack}
            onLeave={clearHover}
          />
        )}
        <CommentsPanel
          threadId={thread}
          accession={assembly.accession}
          sequences={assembly.sequences}
          region={region}
          focusHeading={focusFor !== undefined && focusFor === thread}
          onFocused={onFocused}
          onOpenThread={openThread}
          onClose={() => onCloseThread?.()}
          onShow={(region) => {
            navigateTo(viewState, region)
          }}
        />
      </div>
    </CommentsProvider>
  )
}
