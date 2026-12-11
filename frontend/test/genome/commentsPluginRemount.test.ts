// @vitest-environment jsdom
/* eslint-disable @typescript-eslint/no-explicit-any, @typescript-eslint/no-unsafe-assignment, @typescript-eslint/no-unsafe-member-access, @typescript-eslint/no-unsafe-call, @typescript-eslint/no-unsafe-argument, @typescript-eslint/no-unsafe-return, @typescript-eslint/unbound-method -- JBrowse's session tree is untyped; this file drives it through its real state */
import { getConf } from '@jbrowse/core/configuration'
import { getAdapter } from '@jbrowse/core/data_adapters/dataAdapterCache'
import { getEnv } from '@jbrowse/mobx-state-tree'
import { createViewState } from '@jbrowse/react-linear-genome-view2'
import { expect, it } from 'vitest'
import type { JBrowseConfig } from '../../src/api/catalog'
import { createCommentsPlugin } from '../../src/genome/commentsPlugin'
import { releaseAdapters } from '../../src/genome/jbrowse'
import { viewOptions } from '../../src/genome/viewOptions'

// A file of its own: JBrowse keeps adapter instances by config for the whole module registry, so other tests in
// commentsPlugin.test.ts would otherwise leave an adapter behind that this test must not see.
const ASSEMBLY = 'asm'
const jbrowseConfig: JBrowseConfig = {
  assembly: {
    name: ASSEMBLY,
    sequence: {
      type: 'ReferenceSequenceTrack',
      trackId: 'seq',
      adapter: {
        type: 'FromConfigSequenceAdapter',
        features: [{ refName: 'ctgA', uniqueId: 'a', start: 0, end: 1000, seq: 'A'.repeat(1000) }],
      },
    },
  },
  tracks: [],
  text_search_adapters: [],
  default_track_ids: [],
}

function make(tag: string, calls: string[]) {
  const { plugin, setBridge } = createCommentsPlugin()
  setBridge({
    sequenceNames: () => ['ctgA'],
    markers: () => {
      calls.push(tag)
      return Promise.resolve([])
    },
    openThread: () => undefined,
    hover: () => undefined,
    startDraft: () => undefined,
    annotationSetOfTrack: () => undefined,
    contextPoint: () => undefined,
    clearContextPoint: () => undefined,
  })
  const state = createViewState({
    ...viewOptions(jbrowseConfig, { refName: 'ctgA', start: 0, end: 100 }),
    plugins: [plugin],
  }) as any
  const track = state.session.view.tracks.find((t: any) => t.configuration.trackId === 'comments')
  const request = () =>
    state.session.rpcManager.call(track.rpcSessionId, 'CoreGetFeatures', {
      sessionId: track.rpcSessionId,
      regions: [{ refName: 'ctgA', start: 0, end: 100, assemblyName: ASSEMBLY }],
      adapterConfig: getConf(track, 'adapter'),
    })
  return Object.assign(request, {
    state,
    adapter: () =>
      getAdapter(getEnv(state.session).pluginManager, track.rpcSessionId, getConf(track, 'adapter')) as Promise<{
        dataAdapter: object
      }>,
  })
}

const settle = () => new Promise((resolve) => setTimeout(resolve, 20))

// The view is created again whenever the genome page remounts (the account page and back, a genome switch back to
// the same assembly, StrictMode). JBrowse keeps adapter instances by config, so the new view must not be answered
// by an adapter that still closes over the previous plugin's bridge.
it('a second view state created with the same config is served by its own bridge, not the first one', async () => {
  const calls: string[] = []
  const first = make('first', calls)
  const second = make('second', calls)
  await first()
  await second()
  expect(calls).toEqual(['first', 'second'])
})

it('a request made right after creating the plugin and the view state, before any effect, reaches the bridge', async () => {
  const calls: string[] = []
  const only = make('only', calls)
  await only()
  expect(calls).toEqual(['only'])
})

it('releaseAdapters drops the first view adapter: the next request builds a new one', async () => {
  const calls: string[] = []
  const first = make('first', calls)
  await first()
  const before = await first.adapter()
  releaseAdapters(first.state)
  await settle()
  const after = await first.adapter()
  expect(after.dataAdapter).not.toBe(before.dataAdapter)
})

it('without a release, the same adapter instance is reused for the same view', async () => {
  const first = make('first', [])
  await first()
  expect((await first.adapter()).dataAdapter).toBe((await first.adapter()).dataAdapter)
})

it('releasing the first view does not touch the second view adapter or its bridge', async () => {
  const calls: string[] = []
  const first = make('first', calls)
  const second = make('second', calls)
  await first()
  await second()
  const secondAdapter = (await second.adapter()).dataAdapter
  releaseAdapters(first.state)
  await settle()
  expect((await second.adapter()).dataAdapter).toBe(secondAdapter)
  calls.length = 0
  await second()
  expect(calls).toEqual(['second'])
})

it('calling releaseAdapters twice is harmless, and the view can still be used afterwards', async () => {
  const calls: string[] = []
  const first = make('first', calls)
  await first()
  releaseAdapters(first.state)
  releaseAdapters(first.state)
  await settle()
  calls.length = 0
  await first()
  expect(calls).toEqual(['first'])
})

it('releaseAdapters ignores a state without a session or view', () => {
  expect(() => {
    releaseAdapters({})
    releaseAdapters({ session: {} })
    releaseAdapters({ session: { view: {} } })
    releaseAdapters({ session: { view: { tracks: [] } } })
  }).not.toThrow()
})
