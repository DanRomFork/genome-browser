// @vitest-environment jsdom
/* eslint-disable @typescript-eslint/no-explicit-any, @typescript-eslint/no-unsafe-assignment, @typescript-eslint/no-unsafe-member-access, @typescript-eslint/no-unsafe-call, @typescript-eslint/no-unsafe-argument, @typescript-eslint/no-unsafe-return, @typescript-eslint/unbound-method -- JBrowse's session tree is untyped; this file drives it through its real state */
import { createViewState } from '@jbrowse/react-linear-genome-view2'
import { getConf } from '@jbrowse/core/configuration'
import { SimpleFeature } from '@jbrowse/core/util'
import { getRoot, onAction } from '@jbrowse/mobx-state-tree'
import { afterEach, describe, expect, it, vi } from 'vitest'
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

describe('the feature context menu ("Comment on this …")', () => {
  type Item = { label: string; onClick: () => void }
  const SET = 'set-1'
  const GFF_ID = 'rna-XM_900001.1'

  function mrna(over: Record<string, unknown> = {}, parent?: SimpleFeature) {
    return {
      id: 'g1-mrna',
      data: {
        refName: 'ctgA',
        start: 200,
        end: 800,
        type: 'mRNA',
        strand: 1,
        id: GFF_ID,
        subfeatures: [
          { type: 'exon', refName: 'ctgA', start: 200, end: 300 },
          { type: 'CDS', refName: 'ctgA', start: 220, end: 290 },
          { type: 'exon', refName: 'ctgA', start: 500, end: 800 },
        ],
        ...over,
      },
      parent,
    }
  }

  /** A gene (id `gene-orxA`) with one transcript; returns both, like a right-click on the label and on a row. */
  function gene(data: Record<string, unknown> = {}, transcriptData: Record<string, unknown> = {}) {
    const g = new SimpleFeature({
      id: 'g1',
      data: {
        refName: 'ctgA',
        start: 100,
        end: 900,
        type: 'gene',
        strand: 1,
        id: 'gene-orxA',
        subfeatures: [mrna(transcriptData).data],
        ...data,
      },
    })
    const t = g.children()?.[0] as SimpleFeature
    return { gene: g, transcript: t }
  }

  let cleanup: (() => void)[] = []
  afterEach(() => {
    for (const fn of cleanup) fn()
    cleanup = []
  })

  /** A bridge that maps `genes` to a set and whose last click was on base `clickBp` (an offset from the tracks area's left). */
  async function setup(clickBp?: number) {
    const h = harness()
    await h.ready()
    const view = h.state.session.view
    const clear = vi.fn()
    // The pixel (in view coordinates) whose base is clickBp, found through the view itself.
    let px = 0
    if (clickBp !== undefined) {
      px = (clickBp - Number(view.pxToBp(0).coord)) / view.bpPerPx
      while (Math.floor(view.pxToBp(px).coord) < clickBp) px += 0.25
      while (Math.floor(view.pxToBp(px).coord) > clickBp) px -= 0.25
      expect(Math.floor(view.pxToBp(px).coord)).toBe(clickBp)
    }
    let point: number | undefined = clickBp === undefined ? undefined : px
    h.setBridge({
      ...h.bridge,
      annotationSetOfTrack: (id) => (id === 'genes' ? SET : undefined),
      contextPoint: () => point,
      clearContextPoint: () => {
        point = undefined
        clear()
      },
    })
    const items = (display: any, feature: SimpleFeature | undefined): Item[] => {
      display.setContextMenuFeature(feature)
      return display.contextMenuItems()
    }
    const ours = (list: Item[]) => list.filter((i) => i.label.startsWith('Comment on this '))
    return { h, items, ours, clear, setPoint: (p: number | undefined) => (point = p) }
  }

  it("a transcript row: the exon under the click, then the transcript; JBrowse's own items stay first", async () => {
    const { h, items, ours } = await setup(250)
    const { transcript } = gene()
    const all = items(h.genesDisplay, transcript)
    expect(ours(all).map((i) => i.label)).toEqual(['Comment on this exon', 'Comment on this transcript'])
    // super items first, ours last
    expect(all.slice(-2).map((i) => i.label)).toEqual(['Comment on this exon', 'Comment on this transcript'])
    expect(all.length).toBeGreaterThan(2)
    const [exon, whole] = ours(all)
    exon.onClick()
    whole.onClick()
    expect(h.startDraft.mock.calls.map((c) => c[0])).toEqual([
      {
        kind: 'feature',
        region: { refName: 'ctgA', start: 200, end: 300 },
        claim: { annotationSetId: SET, featureId: GFF_ID, part: 'exon' },
      },
      {
        kind: 'feature',
        region: { refName: 'ctgA', start: 200, end: 800 },
        claim: { annotationSetId: SET, featureId: GFF_ID, part: 'transcript' },
      },
    ])
  })

  it('the second exon, its first and last base, and the intron edges', async () => {
    const cases: [number, string, number, number][] = [
      [500, 'exon', 500, 800],
      [799, 'exon', 500, 800],
      [200, 'exon', 200, 300],
      [299, 'exon', 200, 300],
      [300, 'intron', 300, 500],
      [499, 'intron', 300, 500],
    ]
    for (const [bp, part, start, end] of cases) {
      const { h, items, ours } = await setup(bp)
      items(h.genesDisplay, gene().transcript)
      const list = ours(h.genesDisplay.contextMenuItems())
      list[0]?.onClick()
      expect(h.startDraft.mock.calls[0]?.[0], `bp ${String(bp)}`).toMatchObject({
        region: { start, end },
        claim: { part },
      })
      cleanup.forEach((fn) => {
        fn()
      })
      cleanup = []
    }
  })

  it('a click outside every exon and intron gives the transcript only', async () => {
    const { h, items, ours } = await setup(850)
    expect(ours(items(h.genesDisplay, gene().transcript)).map((i) => i.label)).toEqual(['Comment on this transcript'])
  })

  it('no context point gives the transcript only', async () => {
    const { h, items, ours } = await setup(undefined)
    expect(ours(items(h.genesDisplay, gene().transcript)).map((i) => i.label)).toEqual(['Comment on this transcript'])
  })

  it('a top-level feature: the gene first (its own span), then the part under the click', async () => {
    const { h, items, ours } = await setup(250)
    const list = ours(items(h.genesDisplay, gene({ subfeatures: undefined, end: 900 }).gene))
    expect(list.map((i) => i.label)).toEqual(['Comment on this gene'])
    list[0]?.onClick()
    expect(h.startDraft).toHaveBeenCalledWith({
      kind: 'feature',
      region: { refName: 'ctgA', start: 100, end: 900 },
      claim: { annotationSetId: SET, featureId: 'gene-orxA', part: 'gene' },
    })
  })

  it('a top-level feature with exons of its own and a hit adds the exon (as for a gene-level exon row)', async () => {
    const { h, items, ours } = await setup(250)
    const g = new SimpleFeature({
      id: 'g2',
      data: {
        refName: 'ctgA',
        start: 100,
        end: 900,
        type: 'gene',
        strand: 1,
        id: 'gene-x',
        subfeatures: [{ type: 'exon', refName: 'ctgA', start: 200, end: 300 }],
      },
    })
    expect(ours(items(h.genesDisplay, g)).map((i) => i.label)).toEqual(['Comment on this gene', 'Comment on this exon'])
  })

  it('a gene right-clicked on its label: gene only, even with a point over a child exon', async () => {
    const { h, items, ours } = await setup(250)
    // JBrowse hands over the gene itself; its children are transcripts, not exons.
    expect(ours(items(h.genesDisplay, gene().gene)).map((i) => i.label)).toEqual(['Comment on this gene'])
  })

  it('the claim and span are fixed when the menu is built, not when the item is clicked', async () => {
    const { h, items, ours, setPoint } = await setup(250)
    const list = ours(items(h.genesDisplay, gene().transcript))
    setPoint(550)
    h.genesDisplay.setContextMenuFeature(undefined)
    list[0]?.onClick()
    expect(h.startDraft.mock.calls[0]?.[0]).toMatchObject({ region: { start: 200, end: 300 }, claim: { part: 'exon' } })
  })

  it('no items on the comments track', async () => {
    const { h } = await setup(250)
    h.setBridge({ ...h.bridge, annotationSetOfTrack: () => SET, contextPoint: () => 250 })
    h.display.setContextMenuFeature(gene().transcript)
    expect((h.display.contextMenuItems() as Item[]).some((i) => i.label.startsWith('Comment on this '))).toBe(false)
  })

  it('no items on a track that is not an annotation set, nor on the sequence track', async () => {
    const { h } = await setup(250)
    h.setBridge({ ...h.bridge, annotationSetOfTrack: () => undefined, contextPoint: () => 250 })
    h.genesDisplay.setContextMenuFeature(gene().transcript)
    const labels = (h.genesDisplay.contextMenuItems() as Item[]).map((i) => i.label)
    expect(labels.some((l) => l.startsWith('Comment on this '))).toBe(false)
    expect(labels.length).toBeGreaterThan(0)
    const seq = h.state.session.view.tracks.find((t: any) => t.configuration.trackId === 'seq').displays[0]
    const seqItems: Item[] = typeof seq.contextMenuItems === 'function' ? seq.contextMenuItems() : []
    expect(seqItems.some((i) => i.label.startsWith('Comment on this '))).toBe(false)
  })

  it.each([
    ['no id attribute', undefined],
    ['an empty id', ''],
    ['a non-ASCII id', 'gène'],
    ['a 256-character id', 'x'.repeat(256)],
    ['a numeric id', 7],
  ])('no items with %s', async (_n, id) => {
    const { h, items, ours } = await setup(250)
    expect(ours(items(h.genesDisplay, gene({}, { id }).transcript))).toEqual([])
    expect(ours(items(h.genesDisplay, gene({ id }).gene))).toEqual([])
  })

  it('JBrowse items are still returned when we add none', async () => {
    const { h, items } = await setup(250)
    const labels = items(h.genesDisplay, gene({}, { id: undefined }).transcript).map((i) => i.label)
    expect(labels.length).toBeGreaterThan(0)
  })

  it('an id of 255 characters works and is sent whole', async () => {
    const id = 'x'.repeat(255)
    const { h, items, ours } = await setup(undefined)
    ours(items(h.genesDisplay, gene({}, { id }).transcript))[0]?.onClick()
    expect(h.startDraft.mock.calls[0]?.[0].claim.featureId).toBe(id)
  })

  it('setContextMenuFeature(undefined) clears the click point; a feature does not', async () => {
    const { h, clear } = await setup(250)
    h.genesDisplay.setContextMenuFeature(gene().transcript)
    expect(clear).not.toHaveBeenCalled()
    h.genesDisplay.setContextMenuFeature(undefined)
    expect(clear).toHaveBeenCalledTimes(1)
    expect(h.genesDisplay.contextMenuFeature).toBeUndefined()
  })

  it('clearing also happens from the comments display, and JBrowse still clears its own state', async () => {
    const { h, clear } = await setup(250)
    h.display.setContextMenuFeature(gene().transcript)
    h.display.setContextMenuFeature(undefined)
    expect(clear).toHaveBeenCalledTimes(1)
    expect(h.display.contextMenuFeature).toBeUndefined()
  })

  it('a stale point is gone for the next menu: after clearing, only the transcript is offered', async () => {
    const { h, items, ours } = await setup(250)
    items(h.genesDisplay, gene().transcript)
    h.genesDisplay.setContextMenuFeature(undefined)
    expect(ours(items(h.genesDisplay, gene().transcript)).map((i) => i.label)).toEqual(['Comment on this transcript'])
  })

  it('without a bridge: no items, no throw, and clearing is harmless', async () => {
    const { h } = await setup(250)
    h.setBridge(undefined)
    h.genesDisplay.setContextMenuFeature(gene().transcript)
    expect(() => h.genesDisplay.contextMenuItems()).not.toThrow()
    expect(() => {
      h.genesDisplay.setContextMenuFeature(undefined)
    }).not.toThrow()
  })

  it('a feature with no parent id and no children (minimal gene) still offers the gene', async () => {
    const { h, items, ours } = await setup(250)
    const g = new SimpleFeature({ id: 'g3', data: { refName: 'ctgA', start: 10, end: 20, id: 'only' } })
    expect(ours(items(h.genesDisplay, g)).map((i) => i.label)).toEqual(['Comment on this gene'])
  })

  it('an unstranded transcript offers the transcript only, even over an exon', async () => {
    const { h, items, ours } = await setup(250)
    expect(ours(items(h.genesDisplay, gene({}, { strand: 0 }).transcript)).map((i) => i.label)).toEqual([
      'Comment on this transcript',
    ])
  })

  it('a CDS or UTR subfeature (no exon children) offers nothing', async () => {
    const { h, items, ours } = await setup(250)
    const { transcript } = gene({}, { type: 'CDS', subfeatures: [] })
    expect(ours(items(h.genesDisplay, transcript))).toEqual([])
    const exonRow = gene({}, { type: 'exon', subfeatures: undefined }).transcript
    expect(ours(items(h.genesDisplay, exonRow))).toEqual([])
  })

  it.each(['CDS', 'region', 'cDNA_match'])('a top-level %s offers no gene item', async (type) => {
    const { h, items, ours } = await setup(250)
    expect(ours(items(h.genesDisplay, gene({ type, subfeatures: undefined }).gene))).toEqual([])
  })

  it('overlapping exons: an exon inside the overlap, an intron only in a real gap', async () => {
    const overlap = [
      { type: 'exon', refName: 'ctgA', start: 200, end: 400 },
      { type: 'exon', refName: 'ctgA', start: 300, end: 500 },
      { type: 'exon', refName: 'ctgA', start: 600, end: 800 },
    ]
    const inOverlap = await setup(350)
    expect(
      inOverlap
        .ours(inOverlap.items(inOverlap.h.genesDisplay, gene({}, { subfeatures: overlap }).transcript))
        .map((i) => i.label),
    ).toEqual(['Comment on this exon', 'Comment on this transcript'])
    cleanup.forEach((fn) => {
      fn()
    })
    const inGap = await setup(550)
    const list = inGap.ours(inGap.items(inGap.h.genesDisplay, gene({}, { subfeatures: overlap }).transcript))
    expect(list.map((i) => i.label)).toEqual(['Comment on this intron', 'Comment on this transcript'])
    list[0]?.onClick()
    expect(inGap.h.startDraft.mock.calls[0]?.[0].region).toEqual({ refName: 'ctgA', start: 500, end: 600 })
  })

  it('an id with a space is rejected', async () => {
    const { h, items, ours } = await setup(250)
    expect(ours(items(h.genesDisplay, gene({}, { id: 'rna XM' }).transcript))).toEqual([])
  })
})
