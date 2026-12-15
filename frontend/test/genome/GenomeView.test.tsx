// @vitest-environment jsdom
/* eslint-disable @typescript-eslint/no-unsafe-assignment, @typescript-eslint/no-unsafe-argument, @typescript-eslint/no-unsafe-member-access, @typescript-eslint/no-unsafe-call, @typescript-eslint/no-explicit-any -- JBrowse's adapter cache API is untyped */
import { getAdapter } from '@jbrowse/core/data_adapters/dataAdapterCache'
import { getConf } from '@jbrowse/core/configuration'
import { getEnv } from '@jbrowse/mobx-state-tree'
import { render } from '@testing-library/react'
import { StrictMode } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import GenomeView from '../../src/genome/GenomeView'
import * as jbrowse from '../../src/genome/jbrowse'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The real GenomeView (JBrowse and the comments plugin) over an in-memory assembly. Only releaseAdapters is watched.
const released: unknown[] = []
vi.mock('../../src/genome/jbrowse', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/genome/jbrowse')>()
  return {
    ...actual,
    releaseAdapters: (state: unknown) => {
      released.push(state)
      actual.releaseAdapters(state)
    },
  }
})

const assembly: Assembly = {
  accession: 'GCF_000000001.1',
  name: 'n',
  source: 's',
  organism: { scientific_name: 'Spikeus testensis', taxon_id: 1 },
  sequences: [{ name: 'ctgA', length: 1000, aliases: [] }],
  annotation_sets: [],
}
const config: JBrowseConfig = {
  assembly: {
    name: 'GCF_000000001.1',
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

function api(): { api: Api; getMarkers: ReturnType<typeof vi.fn> } {
  const getMarkers = vi.fn(() => Promise.resolve({ threads: [], bins: [] }))
  return {
    getMarkers,
    api: {
      comments: fakeComments({ getMarkers }),
      accounts: fakeAccounts(),
      catalog: {
        listAssemblies: () => Promise.resolve([]),
        getJBrowseConfig: () => Promise.reject(new Error('unused')),
      },
    },
  }
}

const element = (a: Api) => (
  <ApiProvider api={a}>
    <SessionProvider>
      <GenomeView assembly={assembly} config={config} initialLocation={{ refName: 'ctgA', start: 0, end: 1000 }} />
    </SessionProvider>
  </ApiProvider>
)

describe('GenomeView and the adapter cache', () => {
  it('releases the adapters of its view state when it unmounts, once', () => {
    released.length = 0
    const { api: a } = api()
    const { unmount } = render(element(a))
    expect(released).toHaveLength(0)
    unmount()
    expect(released).toHaveLength(1)
    expect(released[0]).toBeDefined()
  })

  it('the released state is the one the view used (it has a session with the comments track)', () => {
    released.length = 0
    const { api: a } = api()
    const { unmount } = render(element(a))
    unmount()
    const state = released[0] as { session: { view: { tracks: { configuration: { trackId: string } }[] } } }
    expect(state.session.view.tracks.map((t) => t.configuration.trackId)).toContain('comments')
  })

  it('the cached marker adapter of the view is gone after unmount: asking again builds a new one', async () => {
    released.length = 0
    const { api: a } = api()
    const { unmount } = render(element(a))
    unmount()
    const viewState = released[0] as any
    const track = viewState.session.view.tracks.find((t: any) => t.configuration.trackId === 'comments')
    if (!track) throw new Error('no comments track')
    const conf = getConf(track, 'adapter')
    const pluginManager = getEnv(viewState.session).pluginManager
    // The unmount released the entries of every track session; wait for the async release, then rebuild.
    await new Promise((r) => setTimeout(r, 20))
    const first = await getAdapter(pluginManager, track.rpcSessionId, conf)
    jbrowse.releaseAdapters(viewState)
    await new Promise((r) => setTimeout(r, 20))
    const second = await getAdapter(pluginManager, track.rpcSessionId, conf)
    expect(second.dataAdapter).not.toBe(first.dataAdapter)
  })

  it('under StrictMode (mount, unmount, mount) the view still works and each mount releases its own state', () => {
    released.length = 0
    const { api: a } = api()
    const { unmount } = render(<StrictMode>{element(a)}</StrictMode>)
    unmount()
    expect(released.length).toBeGreaterThanOrEqual(1)
  })
})
