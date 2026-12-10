import type { JBrowseConfig } from '../api/catalog'
import { formatLocation, type Region } from './location'

type Json = Record<string, unknown>

export interface ViewOptions {
  assembly: Json
  tracks: Json[]
  aggregateTextSearchAdapters: Json[]
  location: string
  defaultSession: { name: string; view: Json }
}

/** Options for JBrowse's useCreateViewState. Main-thread RPC: no makeWorkerInstance (CSP worker-src 'none'). */
export function viewOptions(config: JBrowseConfig, location: Region): ViewOptions {
  const sequence = config.assembly.sequence as { trackId: string }
  const sessionTrack = (type: string, id: string, displayType: string): Json => ({
    id: `${id}-track`,
    type,
    configuration: id,
    displays: [{ id: `${id}-display`, type: displayType, configuration: `${id}-${displayType}` }],
  })
  return {
    assembly: config.assembly,
    tracks: config.tracks,
    aggregateTextSearchAdapters: config.text_search_adapters,
    location: formatLocation(location),
    defaultSession: {
      name: 'genome-view',
      view: {
        id: 'genome-view',
        type: 'LinearGenomeView',
        tracks: [
          sessionTrack('ReferenceSequenceTrack', sequence.trackId, 'LinearReferenceSequenceDisplay'),
          ...config.default_track_ids.map((id) => sessionTrack('FeatureTrack', id, 'LinearBasicDisplay')),
        ],
      },
    },
  }
}
