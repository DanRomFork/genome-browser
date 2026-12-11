import { describe, expect, it } from 'vitest'
import type { JBrowseConfig } from '../../src/api/catalog'
import { COMMENTS_ADAPTER_TYPE, COMMENTS_TRACK_ID, viewOptions } from '../../src/genome/viewOptions'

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
    // The catalog tracks come first, unchanged and in order; the comments track is appended after them.
    expect(options.tracks.slice(0, config.tracks.length)).toEqual(config.tracks)
    expect(options.tracks).toHaveLength(config.tracks.length + 1)
    expect(options.aggregateTextSearchAdapters).toBe(config.text_search_adapters)
    expect(config).toEqual(copy)
  })

  it('formats the location 1-based without commas', () => {
    expect(viewOptions(config, { refName: 'NC_000002.1', start: 2000, end: 3000 }).location).toBe(
      'NC_000002.1:2001..3000',
    )
  })

  it('opens the sequence track first, then comments, then each default track in order', () => {
    const view = viewOptions(config, location).defaultSession.view as {
      type: string
      tracks: { id: string; type: string; configuration: string; displays: { type: string; configuration: string }[] }[]
    }
    expect(view.type).toBe('LinearGenomeView')
    expect(view.tracks.map((t) => [t.type, t.configuration])).toEqual([
      ['ReferenceSequenceTrack', 'GCF_000000001.1-refseq'],
      ['FeatureTrack', 'comments'],
      ['FeatureTrack', 'annotations-b'],
      ['FeatureTrack', 'annotations-a'],
    ])
    expect(view.tracks[2]?.displays[0]).toMatchObject({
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

  it('shows the sequence and comments tracks when no default tracks are configured', () => {
    const view = viewOptions({ ...config, default_track_ids: [] }, location).defaultSession.view as {
      tracks: { configuration: string }[]
    }
    expect(view.tracks.map((t) => t.configuration)).toEqual(['GCF_000000001.1-refseq', 'comments'])
  })

  describe('the comments track', () => {
    type Track = Record<string, unknown> & {
      trackId: string
      adapter: Record<string, unknown>
      displays: Record<string, unknown>[]
    }
    const track = () => viewOptions(config, location).tracks.at(-1) as Track

    it('is a client-defined FeatureTrack on the assembly with the marker adapter', () => {
      expect(COMMENTS_TRACK_ID).toBe('comments')
      expect(track()).toMatchObject({
        type: 'FeatureTrack',
        trackId: 'comments',
        name: 'Comments',
        assemblyNames: ['GCF_000000001.1'],
        adapter: { type: COMMENTS_ADAPTER_TYPE, assembly: 'GCF_000000001.1' },
      })
    })

    it('draws markers with the canvas renderer, bins grey and threads orange, labels from server fields only', () => {
      const display = track().displays[0] as { displayId: string; renderer: Record<string, unknown> }
      expect(display.displayId).toBe('comments-LinearBasicDisplay')
      expect(display.renderer.type).toBe('CanvasFeatureRenderer')
      expect(String(display.renderer.color1)).toContain("get(feature,'kind')=='bin'")
      expect(display.renderer.labels).toEqual({
        name: "jexl:get(feature,'label')",
        description: "jexl:get(feature,'countText')",
      })
    })

    it('has tooltips off in the session display', () => {
      const view = viewOptions(config, location).defaultSession.view as {
        tracks: { configuration: string; displays: { showTooltips?: boolean; configuration: string }[] }[]
      }
      const comments = view.tracks.find((t) => t.configuration === 'comments')
      expect(comments?.displays[0]).toMatchObject({ showTooltips: false, configuration: 'comments-LinearBasicDisplay' })
      for (const t of view.tracks.filter((x) => x.configuration !== 'comments')) {
        expect(t.displays[0]).not.toHaveProperty('showTooltips')
      }
    })

    it('mentions no user-text field (preview, author, body) anywhere in the config', () => {
      const text = JSON.stringify(track())
      for (const word of ['preview', 'author', 'body', 'display_name']) expect(text).not.toContain(word)
    })

    it('does not change the catalog config object', () => {
      const copy = structuredClone(config)
      viewOptions(config, location)
      expect(config).toEqual(copy)
    })
  })

  it('sets no worker factory or plugins (CSP forbids workers)', () => {
    const options = viewOptions(config, location) as unknown as Record<string, unknown>
    expect(options).not.toHaveProperty('makeWorkerInstance')
    expect(options).not.toHaveProperty('plugins')
  })
})
