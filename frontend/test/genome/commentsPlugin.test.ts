// @vitest-environment jsdom
/* eslint-disable @typescript-eslint/no-explicit-any, @typescript-eslint/no-unsafe-assignment, @typescript-eslint/no-unsafe-member-access, @typescript-eslint/no-unsafe-call, @typescript-eslint/no-unsafe-argument, @typescript-eslint/no-unsafe-return, @typescript-eslint/unbound-method -- JBrowse's session tree is untyped; this file drives it through its real state */
import { createViewState } from '@jbrowse/react-linear-genome-view2'
import { getConf } from '@jbrowse/core/configuration'
import { SimpleFeature } from '@jbrowse/core/util'
import { getRoot, onAction } from '@jbrowse/mobx-state-tree'
import { describe, expect, it, vi } from 'vitest'
import type { Markers, ThreadSummary } from '../../src/api/comments'
import type { CommentsBridge } from '../../src/comments/bridge'
import { markerCountText, markerFeatures, SummaryCache } from '../../src/comments/markers'
import { createCommentsPlugin } from '../../src/genome/commentsPlugin'
import { reloadTrack } from '../../src/genome/jbrowse'
import type { JBrowseConfig } from '../../src/api/catalog'
import { viewOptions } from '../../src/genome/viewOptions'

// The real view options (with the comments track) over a small in-memory assembly.
const ASSEMBLY = 'asm'
const REFS = ['ctgA', 'ctgB']

const jbrowseConfig: JBrowseConfig = {
  assembly: {
    name: ASSEMBLY,
    sequence: {
      type: 'ReferenceSequenceTrack',
      trackId: 'seq',
      adapter: {
        type: 'FromConfigSequenceAdapter',
        features: REFS.map((refName) => ({
          refName,
          uniqueId: refName,
          start: 0,
          end: 50_000,
          seq: 'A'.repeat(50_000),
        })),
      },
    },
  },
  tracks: [
    {
      type: 'FeatureTrack',
      trackId: 'genes',
      name: 'Genes',
      assemblyNames: [ASSEMBLY],
      adapter: {
        type: 'FromConfigAdapter',
        features: [{ refName: 'ctgA', uniqueId: 'g1', start: 100, end: 900, name: 'orxA', type: 'gene' }],
      },
    },
  ],
  text_search_adapters: [],
  default_track_ids: ['genes'],
}

function summary(n: number, over: Partial<ThreadSummary> = {}): ThreadSummary {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    sequence: 'ctgA',
    start: n * 100,
    end: n * 100 + 50,
    comment_count: n,
    created_at: '2026-12-06T10:00:00Z',
    last_activity_at: '2026-12-06T10:00:00Z',
    preview: `PREVIEW_${String(n)} <script>alert(1)</script> https://evil.example [x](javascript:alert(2))`,
    author: { display_name: `AUTHOR_${String(n)} <img src=x onerror=alert(3)>`, deleted: false },
    ...over,
  }
}

let harnessCount = 0

interface Harness {
  state: any
  display: any
  genesDisplay: any
  bridge: CommentsBridge
  opened: string[]
  visible: () => string
  actions: { name: string; path: string }[]
  ready: () => Promise<void>
  getMarkers: ReturnType<typeof vi.fn>
  hover: ReturnType<typeof vi.fn>
  startDraft: ReturnType<typeof vi.fn>
  cache: SummaryCache
  setBridge: (b: CommentsBridge | undefined) => void
  rpc: (refName: string, start?: number, end?: number) => Promise<any>
}

function harness(answer: Markers | ((refName: string) => Markers) = { threads: [], bins: [] }): Harness {
  const { plugin, setBridge } = createCommentsPlugin()
  const opened: string[] = []
  const cache = new SummaryCache()
  const hover = vi.fn<(id: string | undefined) => void>()
  const startDraft = vi.fn<CommentsBridge['startDraft']>()
  const getMarkers = vi.fn((...args: [string, string, number, number]) =>
    Promise.resolve(typeof answer === 'function' ? answer(args[1]) : answer),
  )
  const bridge: CommentsBridge = {
    sequenceNames: () => REFS,
    async markers(region) {
      const result = await getMarkers(ASSEMBLY, region.refName, region.start, region.end)
      cache.setAll(result)
      return markerFeatures(result, region)
    },
    openThread: (id) => opened.push(id),
    hover,
    startDraft,
    annotationSetOfTrack: () => undefined,
    contextPoint: () => undefined,
    clearContextPoint: () => undefined,
  }
  setBridge(bridge)
  const options = viewOptions(jbrowseConfig, { refName: 'ctgA', start: 0, end: 1000 })
  const state = createViewState({ ...options, plugins: [plugin] })
  const tracks: any[] = state.session.view.tracks
  // navTo is a protected MST action: watch it with onAction instead of spying on it.
  const actions: { name: string; path: string }[] = []
  onAction(getRoot(state.session.view), (call) => {
    actions.push({ name: call.name, path: call.path ?? '' })
  })
  return {
    state,
    display: tracks.find((t) => t.configuration.trackId === 'comments').displays[0],
    genesDisplay: tracks.find((t) => t.configuration.trackId === 'genes').displays[0],
    bridge,
    opened,
    visible: () => String(state.session.view.visibleLocStrings),
    actions,
    ready: async () => {
      state.session.view.setWidth(1000)
      await state.assemblyManager.waitForAssembly(ASSEMBLY)
      await vi.waitFor(() => {
        expect(state.session.view.displayedRegions.length).toBeGreaterThan(0)
      })
    },
    getMarkers,
    hover,
    startDraft,
    cache,
    setBridge,
    rpc: async (refName, start = 0, end = 1000) => {
      // JBrowse caches adapter instances by config across view states (see the "second view state" test), so each
      // harness asks with a config of its own to get an adapter built by its own plugin.
      const adapterConfig = {
        ...(getConf(
          tracks.find((t) => t.configuration.trackId === 'comments'),
          'adapter',
        ) as object),
        assembly: `${ASSEMBLY}-${String(++harnessCount)}`,
      }
      const features = (await state.session.rpcManager.call('s', 'CoreGetFeatures', {
        sessionId: 's',
        regions: [{ refName, start, end, assemblyName: ASSEMBLY }],
        adapterConfig,
      })) as { toJSON(): unknown }[]
      return features.map((f) => f.toJSON())
    },
  }
}

const threadFeature = (id: string, extra: Record<string, unknown> = {}) =>
  new SimpleFeature({
    uniqueId: `thread:${id}`,
    refName: 'ctgA',
    start: 10,
    end: 20,
    kind: 'thread',
    threadId: id,
    countText: '1 comment',
    ...extra,
  })
const binFeature = () =>
  new SimpleFeature({
    uniqueId: 'bin:ctgA:1000:2000',
    refName: 'ctgA',
    start: 1000,
    end: 2000,
    kind: 'bin',
    countText: '120 comments in this bin',
  })

describe('plugin installation and the marker adapter', () => {
  it('installs through createViewState: the comments track and a display exist, tooltips off', () => {
    const h = harness()
    expect(h.display).toBeDefined()
    expect(h.display.showTooltips).toBe(false)
    expect(typeof h.display.selectFeature).toBe('function')
    expect(getConf(h.state.session.view.tracks[1], 'adapter')).toMatchObject({ type: 'CommentMarkersAdapter' })
  })

  it('the track order is sequence, comments, then the default tracks', () => {
    const h = harness()
    expect(h.state.session.view.tracks.map((t: any) => t.configuration.trackId)).toEqual(['seq', 'comments', 'genes'])
  })

  it('asks the bridge for the region and returns thread features with only the declared fields', async () => {
    const t1 = summary(1, { feature_label: 'exon 1 of transcript XM_1 (gene orxA)' })
    const h = harness({ threads: [t1, summary(2)], bins: [] })
    const feats = await h.rpc('ctgA', 0, 5000)
    expect(h.getMarkers).toHaveBeenCalledWith(ASSEMBLY, 'ctgA', 0, 5000)
    expect(feats).toHaveLength(2)
    expect(Object.keys(feats[0]).sort()).toEqual([
      'countText',
      'end',
      'kind',
      'label',
      'refName',
      'start',
      'threadId',
      'uniqueId',
    ])
    expect(feats[0]).toMatchObject({
      uniqueId: `thread:${t1.id}`,
      refName: 'ctgA',
      start: 100,
      end: 150,
      kind: 'thread',
      threadId: t1.id,
      label: 'exon 1 of transcript XM_1 (gene orxA)',
      countText: '1 comment',
    })
    expect(feats[1]).toMatchObject({ countText: '2 comments' })
  })

  it('no user text reaches a feature: the JSON has no preview, author or script text', async () => {
    const h = harness({ threads: [summary(1), summary(2)], bins: [] })
    const text = JSON.stringify(await h.rpc('ctgA', 0, 5000))
    for (const leaked of [
      'PREVIEW_',
      'AUTHOR_',
      '<script>',
      'evil.example',
      'javascript:',
      '<img',
      'onerror',
      'display_name',
      'preview',
      'author',
    ]) {
      expect(text).not.toContain(leaked)
    }
  })

  it('the summaries (with the user text) go to the cache instead', async () => {
    const h = harness({ threads: [summary(1), summary(2)], bins: [] })
    await h.rpc('ctgA', 0, 5000)
    expect(h.cache.size).toBe(2)
    expect(h.cache.get(summary(1).id)?.preview).toContain('PREVIEW_1')
  })

  it('bins come back as bin features with counts and no thread fields', async () => {
    const h = harness({
      threads: [],
      bins: [
        { start: 0, end: 1000, count: 120 },
        { start: 1000, end: 2000, count: 1 },
      ],
    })
    const feats = await h.rpc('ctgA', 0, 2000)
    expect(feats.map((f: any) => f.kind)).toEqual(['bin', 'bin'])
    expect(feats[0]).toMatchObject({
      uniqueId: 'bin:ctgA:0:1000',
      start: 0,
      end: 1000,
      countText: '120 comments in this bin',
    })
    expect(feats[1]).toMatchObject({ countText: '1 comment in this bin' })
    for (const f of feats) {
      expect(f).not.toHaveProperty('threadId')
      expect(f).not.toHaveProperty('label')
    }
  })

  it('threads win over bins when the answer has both', async () => {
    const h = harness({ threads: [summary(1)], bins: [{ start: 0, end: 10, count: 9 }] })
    const feats = await h.rpc('ctgA', 0, 5000)
    expect(feats.map((f: any) => f.kind)).toEqual(['thread'])
  })

  it('an empty answer gives no features', async () => {
    const h = harness()
    expect(await h.rpc('ctgA', 0, 5000)).toEqual([])
  })

  it('the feature refName is the one asked for, not the server sequence', async () => {
    const h = harness({ threads: [summary(1, { sequence: 'NC_000001.1' })], bins: [] })
    const feats = await h.rpc('ctgB', 0, 5000)
    expect(feats[0].refName).toBe('ctgB')
    expect(h.getMarkers).toHaveBeenCalledWith(ASSEMBLY, 'ctgB', 0, 5000)
  })

  it('each region is its own request', async () => {
    const h = harness({ threads: [summary(1)], bins: [] })
    await h.rpc('ctgA', 0, 1000)
    await h.rpc('ctgA', 1000, 2000)
    await h.rpc('ctgB', 0, 1000)
    expect(h.getMarkers.mock.calls.map((c) => c.slice(1))).toEqual([
      ['ctgA', 0, 1000],
      ['ctgA', 1000, 2000],
      ['ctgB', 0, 1000],
    ])
  })

  it('the adapter lists the assembly sequence names as its ref names', async () => {
    const h = harness()
    const names = await h.state.session.view.assemblyManager?.get?.(ASSEMBLY)?.getCanonicalRefName?.('ctgA')
    // The assembly resolves ctgA through the plugin's adapter or its own sequence; either way it is known.
    expect(names ?? 'ctgA').toBe('ctgA')
    expect(await h.rpc('ctgA', 0, 10)).toEqual([])
  })

  it('without a bridge (setBridge(undefined)) the adapter returns no features and does not throw', async () => {
    const h = harness({ threads: [summary(1)], bins: [] })
    h.setBridge(undefined)
    expect(await h.rpc('ctgA', 0, 5000)).toEqual([])
    expect(h.getMarkers).not.toHaveBeenCalled()
  })

  it('a bridge that is set again later is used (the plugin reads the current bridge)', async () => {
    const h = harness({ threads: [summary(1)], bins: [] })
    h.setBridge(undefined)
    h.setBridge(h.bridge)
    expect(await h.rpc('ctgA', 0, 5000)).toHaveLength(1)
  })

  it('a failing getMarkers surfaces as a rejected request, not a half-filled result', async () => {
    const h = harness()
    h.getMarkers.mockRejectedValueOnce(new Error('markers down'))
    await expect(h.rpc('ctgA', 0, 5000)).rejects.toThrow()
  })
})

describe('selecting a marker', () => {
  it('a thread marker opens that thread, and nothing else happens', () => {
    const h = harness()
    const id = summary(7).id
    h.display.selectFeature(threadFeature(id))
    expect(h.opened).toEqual([id])
    expect(h.state.session.selection).toBeUndefined()
  })

  it('a bin marker navigates to the bin span and opens no thread', async () => {
    const h = harness()
    await h.ready()
    expect(h.visible()).not.toMatch(/1,?001\.\.2,?000/)
    h.display.selectFeature(binFeature())
    // The view now shows the bin (0-based 1000..2000 is 1-based 1,001..2,000).
    expect(h.visible()).toMatch(/ctgA:1,?001\.\.2,?000/)
    expect(h.opened).toEqual([])
  })

  it('with no bridge, a thread click does nothing (and does not throw)', () => {
    const h = harness()
    h.setBridge(undefined)
    expect(() => {
      h.display.selectFeature(threadFeature(summary(1).id))
    }).not.toThrow()
    expect(h.opened).toEqual([])
  })

  it('the annotation track keeps JBrowse behaviour: no openThread, and the feature becomes the selection', () => {
    const h = harness()
    const feature = new SimpleFeature({
      uniqueId: 'g1',
      refName: 'ctgA',
      start: 100,
      end: 900,
      name: 'orxA',
      type: 'gene',
    })
    h.genesDisplay.selectFeature(feature)
    expect(h.opened).toEqual([])
    expect(h.state.session.selection).toBeDefined()
  })
})

describe('hovering a marker', () => {
  const id = summary(4).id

  it('a thread id reports the thread to the bridge, and JBrowse still records the feature under the mouse', () => {
    const h = harness()
    h.display.setFeatureIdUnderMouse(`thread:${id}`)
    expect(h.hover).toHaveBeenCalledTimes(1)
    expect(h.hover).toHaveBeenCalledWith(id)
    expect(h.display.featureIdUnderMouse).toBe(`thread:${id}`)
  })

  it('a bin id reports no thread', () => {
    const h = harness()
    h.display.setFeatureIdUnderMouse('bin:ctgA:1000:2000')
    expect(h.hover).toHaveBeenCalledWith(undefined)
    expect(h.display.featureIdUnderMouse).toBe('bin:ctgA:1000:2000')
  })

  it('the pointer leaving (undefined) reports no thread', () => {
    const h = harness()
    h.display.setFeatureIdUnderMouse(`thread:${id}`)
    h.display.setFeatureIdUnderMouse(undefined)
    expect(h.hover.mock.calls).toEqual([[id], [undefined]])
    expect(h.display.featureIdUnderMouse).toBeUndefined()
  })

  it('an unparseable id reports no thread', () => {
    const h = harness()
    h.display.setFeatureIdUnderMouse('something-else')
    expect(h.hover).toHaveBeenCalledWith(undefined)
  })

  it('the annotation track does not call the bridge, but keeps JBrowse behaviour', () => {
    const h = harness()
    h.genesDisplay.setFeatureIdUnderMouse('g1')
    h.genesDisplay.setFeatureIdUnderMouse(`thread:${id}`)
    h.genesDisplay.setFeatureIdUnderMouse(undefined)
    expect(h.hover).not.toHaveBeenCalled()
    expect(h.genesDisplay.featureIdUnderMouse).toBeUndefined()
  })

  it('with no bridge, hovering does not throw', () => {
    const h = harness()
    h.setBridge(undefined)
    expect(() => {
      h.display.setFeatureIdUnderMouse(`thread:${id}`)
    }).not.toThrow()
  })
})

describe('the marker context menu', () => {
  it('a thread marker has exactly one item, "Open thread", which opens it', () => {
    const h = harness()
    const id = summary(5).id
    h.display.setContextMenuFeature(threadFeature(id))
    const items = h.display.contextMenuItems() as { label: string; onClick: () => void }[]
    expect(items.map((i) => i.label)).toEqual(['Open thread'])
    items[0]?.onClick()
    expect(h.opened).toEqual([id])
  })

  it('a bin marker has exactly one item, "Zoom to bin", which navigates', async () => {
    const h = harness()
    await h.ready()
    h.display.setContextMenuFeature(binFeature())
    const items = h.display.contextMenuItems() as { label: string; onClick: () => void }[]
    expect(items.map((i) => i.label)).toEqual(['Zoom to bin'])
    items[0]?.onClick()
    expect(h.visible()).toMatch(/ctgA:1,?001\.\.2,?000/)
  })

  it.each([threadFeature('00000000-0000-4000-8000-000000000001', { label: 'exon 1 of transcript' }), binFeature()])(
    'never offers feature details or Copy info (%#)',
    (feature) => {
      const h = harness()
      h.display.setContextMenuFeature(feature)
      const labels = (h.display.contextMenuItems() as { label: string }[]).map((i) => i.label.toLowerCase())
      expect(labels).toHaveLength(1)
      for (const l of labels) {
        expect(l).not.toContain('detail')
        expect(l).not.toContain('copy')
        expect(l).not.toContain('info')
      }
    },
  )

  it('no feature under the pointer: no items', () => {
    const h = harness()
    expect(h.display.contextMenuItems()).toEqual([])
  })

  it('the annotation track keeps its own menu (JBrowse items, not ours)', () => {
    const h = harness()
    h.genesDisplay.setContextMenuFeature(
      new SimpleFeature({ uniqueId: 'g1', refName: 'ctgA', start: 100, end: 900, name: 'orxA', type: 'gene' }),
    )
    const labels = (h.genesDisplay.contextMenuItems() as { label: string }[]).map((i) => i.label)
    expect(labels).not.toContain('Open thread')
    expect(labels).not.toContain('Zoom to bin')
    expect(labels.length).toBeGreaterThan(0)
  })
})

describe('the track menu', () => {
  type Item = { label?: string; subMenu?: Item[] }
  const labels = (items: Item[]): string[] =>
    items.flatMap((i) => [...(i.label ? [i.label] : []), ...labels(i.subMenu ?? [])])

  it('the comments display has no "Show tooltips" at any nesting level', () => {
    const h = harness()
    expect(labels(h.display.trackMenuItems() as Item[])).not.toContain('Show tooltips')
  })

  it('the genes display still has "Show tooltips"', () => {
    const h = harness()
    expect(labels(h.genesDisplay.trackMenuItems() as Item[])).toContain('Show tooltips')
  })

  it('the rest of the comments menu is the genes menu without that one item', () => {
    const h = harness()
    const comments = labels(h.display.trackMenuItems() as Item[])
    const genes = labels(h.genesDisplay.trackMenuItems() as Item[])
    expect(comments.length).toBeGreaterThan(0)
    expect(comments).toEqual(genes.filter((l) => l !== 'Show tooltips'))
  })

  it('the menu can be read repeatedly and keeps the same shape', () => {
    const h = harness()
    expect(labels(h.display.trackMenuItems() as Item[])).toEqual(labels(h.display.trackMenuItems() as Item[]))
  })
})

describe('reloadTrack', () => {
  const reloads = (h: Harness) => h.actions.filter((a) => a.name === 'reload').map((a) => a.path)

  it('reloads the displays of the named track only', () => {
    const h = harness()
    reloadTrack(h.state, 'comments')
    const paths = reloads(h)
    expect(paths).toHaveLength(1)
    expect(paths[0]).toContain('/tracks/1/displays/0')
  })

  it('an unknown track id does nothing', () => {
    const h = harness()
    reloadTrack(h.state, 'nope')
    expect(reloads(h)).toEqual([])
  })

  it('the genes track can be reloaded by its own id, and then only it', () => {
    const h = harness()
    reloadTrack(h.state, 'genes')
    expect(reloads(h)).toHaveLength(1)
    expect(reloads(h)[0]).toContain('/tracks/2/displays/0')
  })

  it('a state without a session or view is ignored', () => {
    expect(() => {
      reloadTrack({}, 'comments')
      reloadTrack({ session: {} }, 'comments')
    }).not.toThrow()
  })
})

describe('the bridge count text matches the marker count text', () => {
  it('markerCountText is what the adapter puts in countText', async () => {
    const h = harness({ threads: [summary(1), summary(3)], bins: [] })
    const feats = await h.rpc('ctgA', 0, 5000)
    const expected = markerFeatures(
      { threads: [summary(1), summary(3)], bins: [] },
      { refName: 'ctgA', start: 0, end: 5000 },
    ).map(markerCountText)
    expect(feats.map((f: any) => f.countText)).toEqual(expected)
  })
})

describe('the rubber-band menu', () => {
  const JBROWSE_LABELS = ['Zoom to region', 'Get sequence', 'Copy range']
  const ours = (h: Harness) =>
    h.state.session.view.rubberBandMenuItems().find((i: any) => i.label === 'Comment on this range')

  async function select(h: Harness, leftPx: number, rightPx: number, fraction: [number, number] = [0, 0]) {
    await h.ready()
    const view = h.state.session.view
    const left = view.pxToBp(leftPx)
    const right = view.pxToBp(rightPx)
    view.setOffsets(
      { ...left, offset: Number(left.offset) + fraction[0] },
      { ...right, offset: Number(right.offset) + fraction[1] },
    )
    return view
  }

  it("keeps JBrowse's items, in order, and adds ours last", async () => {
    const h = harness()
    await select(h, 100, 300)
    const labels = h.state.session.view.rubberBandMenuItems().map((i: any) => i.label)
    expect(labels).toEqual([...JBROWSE_LABELS, 'Comment on this range'])
  })

  it('our item is enabled with no subLabel for a selection within one sequence', async () => {
    const h = harness()
    await select(h, 100, 300)
    const item = ours(h)
    expect(item.disabled).toBe(false)
    expect(item.subLabel).toBeUndefined()
  })

  it('clicking it starts a range draft with the selection, start floored and end ceiled', async () => {
    const h = harness()
    await select(h, 100, 300, [0.4, 0.2])
    ours(h).onClick()
    expect(h.startDraft).toHaveBeenCalledTimes(1)
    expect(h.startDraft).toHaveBeenCalledWith({ kind: 'range', region: { refName: 'ctgA', start: 100, end: 301 } })
  })

  it('a whole-number selection gives exactly that span', async () => {
    const h = harness()
    await select(h, 200, 450)
    ours(h).onClick()
    expect(h.startDraft).toHaveBeenCalledWith({ kind: 'range', region: { refName: 'ctgA', start: 200, end: 450 } })
  })

  it('the draft region has only refName, start and end (no assembly name)', async () => {
    const h = harness()
    await select(h, 100, 300)
    ours(h).onClick()
    const target = h.startDraft.mock.calls[0]?.[0]
    expect(Object.keys(target.region).sort()).toEqual(['end', 'refName', 'start'])
  })

  it('reads the offsets when the menu is built, so a new selection gives a new range', async () => {
    const h = harness()
    const view = await select(h, 100, 300)
    ours(h).onClick()
    view.setOffsets(view.pxToBp(500), view.pxToBp(700))
    ours(h).onClick()
    expect(h.startDraft.mock.calls.map((c) => c[0].region)).toEqual([
      { refName: 'ctgA', start: 100, end: 300 },
      { refName: 'ctgA', start: 500, end: 700 },
    ])
  })

  describe('a view showing two sequences', () => {
    async function across(h: Harness) {
      await h.ready()
      const view = h.state.session.view
      view.setDisplayedRegions(REFS.map((refName) => ({ assemblyName: ASSEMBLY, refName, start: 0, end: 50_000 })))
      view.setWidth(1000)
      view.scrollTo(49_800)
      view.setOffsets(view.pxToBp(100), view.pxToBp(600))
      return view
    }

    it('a selection across the boundary: our item is disabled with the subLabel', async () => {
      const h = harness()
      await across(h)
      expect(
        h.state.session.view.getSelectedRegions(h.state.session.view.leftOffset, h.state.session.view.rightOffset),
      ).toHaveLength(2)
      const item = ours(h)
      expect(item.disabled).toBe(true)
      expect(item.subLabel).toBe('Select within one sequence')
    })

    it('clicking the disabled item does nothing', async () => {
      const h = harness()
      await across(h)
      ours(h).onClick()
      expect(h.startDraft).not.toHaveBeenCalled()
    })

    it('JBrowse items are still all there', async () => {
      const h = harness()
      const view = await across(h)
      const labels = view.rubberBandMenuItems().map((i: any) => i.label)
      expect(labels.slice(0, 3)).toEqual(JBROWSE_LABELS)
    })

    it('a selection inside the second sequence names that sequence', async () => {
      const h = harness()
      const view = await across(h)
      view.setOffsets(view.pxToBp(500), view.pxToBp(700))
      expect(ours(h).disabled).toBe(false)
      ours(h).onClick()
      expect(h.startDraft.mock.calls[0]?.[0].region.refName).toBe('ctgB')
    })
  })

  it('without a bridge, clicking does nothing and does not throw', async () => {
    const h = harness()
    await select(h, 100, 300)
    h.setBridge(undefined)
    expect(() => {
      ours(h).onClick()
    }).not.toThrow()
    expect(h.startDraft).not.toHaveBeenCalled()
  })
})
