import { describe, expect, it } from 'vitest'
import type { JBrowseConfig } from '../../src/api/catalog'
import { viewOptions } from '../../src/genome/viewOptions'

const config: JBrowseConfig = {
  assembly: {
    name: 'GCF_000000001.1',
    sequence: { trackId: 'GCF_000000001.1-refseq', type: 'ReferenceSequenceTrack' },
  },
  tracks: [
    { trackId: 'annotations-a', type: 'FeatureTrack', name: 'A' },
    { trackId: 'annotations-b', type: 'FeatureTrack', name: 'B' },
  ],
  text_search_adapters: [{ textSearchAdapterId: 'ix-a', type: 'TrixTextSearchAdapter' }],
  default_track_ids: ['annotations-b', 'annotations-a'],
}
const location = { refName: 'NC_000001.1', start: 0, end: 5000 }

describe('viewOptions', () => {
  it('passes the assembly, tracks and text search adapters through unchanged', () => {
    const copy = structuredClone(config)
    const options = viewOptions(config, location)
    expect(options.assembly).toBe(config.assembly)
    expect(options.tracks).toBe(config.tracks)
    expect(options.aggregateTextSearchAdapters).toBe(config.text_search_adapters)
    expect(config).toEqual(copy)
  })

  it('formats the location 1-based without commas', () => {
    expect(viewOptions(config, { refName: 'NC_000002.1', start: 2000, end: 3000 }).location).toBe(
      'NC_000002.1:2001..3000',
    )
  })

  it('opens the sequence track first, then each default track in order', () => {
    const view = viewOptions(config, location).defaultSession.view as {
      type: string
      tracks: { id: string; type: string; configuration: string; displays: { type: string; configuration: string }[] }[]
    }
    expect(view.type).toBe('LinearGenomeView')
    expect(view.tracks.map((t) => [t.type, t.configuration])).toEqual([
      ['ReferenceSequenceTrack', 'GCF_000000001.1-refseq'],
      ['FeatureTrack', 'annotations-b'],
      ['FeatureTrack', 'annotations-a'],
    ])
    expect(view.tracks[1]?.displays[0]).toMatchObject({
      type: 'LinearBasicDisplay',
      configuration: 'annotations-b-LinearBasicDisplay',
    })
    expect(view.tracks[0]?.displays[0]?.type).toBe('LinearReferenceSequenceDisplay')
  })

  it('gives every session track and display a unique id', () => {
    const view = viewOptions(config, location).defaultSession.view as {
      tracks: { id: string; displays: { id: string }[] }[]
    }
    const ids = view.tracks.flatMap((t) => [t.id, ...t.displays.map((d) => d.id)])
    expect(new Set(ids).size).toBe(ids.length)
  })

  it('shows only the sequence track when no default tracks are configured', () => {
    const view = viewOptions({ ...config, default_track_ids: [] }, location).defaultSession.view as {
      tracks: unknown[]
    }
    expect(view.tracks).toHaveLength(1)
  })

  it('sets no worker factory or plugins (CSP forbids workers)', () => {
    const options = viewOptions(config, location) as unknown as Record<string, unknown>
    expect(options).not.toHaveProperty('makeWorkerInstance')
    expect(options).not.toHaveProperty('plugins')
  })
})
