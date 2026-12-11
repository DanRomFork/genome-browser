import type { JBrowseConfig } from '../api/catalog'
import { formatLocation, type Region } from './location'

type Json = Record<string, unknown>

export const COMMENTS_TRACK_ID = 'comments'
export const COMMENTS_ADAPTER_TYPE = 'CommentMarkersAdapter'

export interface ViewOptions {
  assembly: Json
  tracks: Json[]
  aggregateTextSearchAdapters: Json[]
  location: string
  defaultSession: { name: string; view: Json }
}

/** Defined by the client, not catalog data. Colours and labels are JBrowse expressions over server-computed fields. */
function commentsTrack(assemblyName: string): Json {
  return {
    type: 'FeatureTrack',
    trackId: COMMENTS_TRACK_ID,
    name: 'Comments',
    assemblyNames: [assemblyName],
    adapter: { type: COMMENTS_ADAPTER_TYPE, assembly: assemblyName },
    displays: [
      {
        type: 'LinearBasicDisplay',
        displayId: `${COMMENTS_TRACK_ID}-LinearBasicDisplay`,
        renderer: {
          type: 'CanvasFeatureRenderer',
          color1: "jexl:get(feature,'kind')=='bin'?'#9e9e9e':'#e6550d'",
          labels: { name: "jexl:get(feature,'label')", description: "jexl:get(feature,'countText')" },
        },
      },
    ],
  }
}

/** Options for JBrowse's useCreateViewState. Main-thread RPC: no makeWorkerInstance (CSP worker-src 'none'). */
export function viewOptions(config: JBrowseConfig, location: Region): ViewOptions {
  const sequence = config.assembly.sequence as { trackId: string }
  const sessionTrack = (type: string, id: string, displayType: string, display: Json = {}): Json => ({
    id: `${id}-track`,
    type,
    configuration: id,
    displays: [{ id: `${id}-display`, type: displayType, configuration: `${id}-${displayType}`, ...display }],
  })
  const assemblyName = config.assembly.name as string
  return {
    assembly: config.assembly,
    tracks: [...config.tracks, commentsTrack(assemblyName)],
    aggregateTextSearchAdapters: config.text_search_adapters,
    location: formatLocation(location),
    defaultSession: {
      name: 'genome-view',
      view: {
        id: 'genome-view',
        type: 'LinearGenomeView',
        tracks: [
          sessionTrack('ReferenceSequenceTrack', sequence.trackId, 'LinearReferenceSequenceDisplay'),
          // Tooltips are off: a JBrowse tooltip would render HTML, and our own hover shows the preview.
          sessionTrack('FeatureTrack', COMMENTS_TRACK_ID, 'LinearBasicDisplay', { showTooltips: false }),
          ...config.default_track_ids.map((id) => sessionTrack('FeatureTrack', id, 'LinearBasicDisplay')),
        ],
      },
    },
  }
}
