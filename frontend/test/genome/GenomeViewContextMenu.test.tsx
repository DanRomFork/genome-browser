// @vitest-environment jsdom
import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { CommentsBridge } from '../../src/comments/bridge'
import { MemoryRouter } from 'react-router'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import GenomeView from '../../src/genome/GenomeView'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The real GenomeView and plugin; the plugin factory is wrapped only to capture the bridge JBrowse would call, so the
// test can report a hover the way the comments display does (that path is covered in commentsPlugin.test.ts).
const captured: { bridge?: CommentsBridge; viewId?: string } = {}
vi.mock('../../src/genome/commentsPlugin', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/genome/commentsPlugin')>()
  return {
    ...actual,
    createCommentsPlugin: () => {
      const created = actual.createCommentsPlugin()
      return {
        ...created,
        setBridge: (b: CommentsBridge | undefined) => {
          captured.bridge = b
          created.setBridge(b)
        },
      }
    },
  }
})
// useViewState is wrapped only to learn the view id, which names the track containers JBrowse draws.
vi.mock('../../src/genome/jbrowse', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/genome/jbrowse')>()
  return {
    ...actual,
    useViewState: (...args: Parameters<typeof actual.useViewState>) => {
      const state = actual.useViewState(...args)
      captured.viewId = (state as { session?: { view?: { id?: string } } }).session?.view?.id
      return state
    },
  }
})
const assembly: Assembly = {
  accession: 'GCF_000000001.1',
  name: 'n',
  source: 's',
  organism: { scientific_name: 'Spikeus testensis', taxon_id: 1 },
  sequences: [{ name: 'ctgA', length: 1000, aliases: [] }],
  annotation_sets: [{ id: 'set-1' } as Assembly['annotation_sets'][number]],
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

function setup() {
  const api: Api = {
    comments: fakeComments({ getMarkers: () => Promise.resolve({ threads: [], bins: [] }) }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const view = render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <GenomeView
            assembly={assembly}
            config={config}
            initialLocation={{ refName: 'ctgA', start: 0, end: 1000 }}
            thread={undefined}
            onOpenThread={vi.fn()}
          />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  const workspace = view.container.querySelector('.workspace')
  if (!workspace) throw new Error('no workspace')
  const bridge = (): CommentsBridge => {
    if (!captured.bridge) throw new Error('no bridge')
    return captured.bridge
  }
  // jsdom draws no tracks: stand-ins for the tracks container (with a child) and for something else in the view.
  const tracks = document.createElement('div')
  tracks.setAttribute('data-testid', 'tracksContainer')
  const inner = document.createElement('canvas')
  tracks.append(inner)
  const toolbar = document.createElement('div')
  workspace.append(tracks, toolbar)
  return { workspace, bridge, tracks, inner, toolbar }
}

describe('GenomeView right-click context point', () => {
  const LEFT = 100

  function withLeft(tracks: Element) {
    tracks.getBoundingClientRect = () => new DOMRect(LEFT, 0, 800, 50)
  }

  it('records the offset from the tracks container left for a right-click inside it (also on a descendant)', async () => {
    const { bridge, tracks, inner } = setup()
    withLeft(tracks)
    await screen.findByText('No comments in view.')
    expect(bridge().contextPoint()).toBeUndefined()
    fireEvent.contextMenu(tracks, { clientX: 321, button: 2 })
    expect(bridge().contextPoint()).toBe(221)
    fireEvent.contextMenu(inner, { clientX: 177, button: 2 })
    expect(bridge().contextPoint()).toBe(77)
  })

  it('a Ctrl+click on macOS (button 0 with ctrlKey) records the point', async () => {
    const { bridge, tracks } = setup()
    withLeft(tracks)
    await screen.findByText('No comments in view.')
    fireEvent.contextMenu(tracks, { clientX: 300, button: 0, ctrlKey: true })
    expect(bridge().contextPoint()).toBe(200)
  })

  it('a keyboard-opened menu (button 0, no Ctrl) records nothing, and forgets an earlier point', async () => {
    const { bridge, tracks } = setup()
    withLeft(tracks)
    await screen.findByText('No comments in view.')
    fireEvent.contextMenu(tracks, { clientX: 0, button: 0 })
    expect(bridge().contextPoint()).toBeUndefined()
    fireEvent.contextMenu(tracks, { clientX: 321, button: 2 })
    fireEvent.contextMenu(tracks, { clientX: 5, button: 0 })
    expect(bridge().contextPoint()).toBeUndefined()
  })

  it('a contextmenu outside the tracks container clears the point', async () => {
    const { bridge, tracks, toolbar, workspace } = setup()
    withLeft(tracks)
    await screen.findByText('No comments in view.')
    fireEvent.contextMenu(tracks, { clientX: 321, button: 2 })
    fireEvent.contextMenu(toolbar, { clientX: 5, button: 2 })
    expect(bridge().contextPoint()).toBeUndefined()
    fireEvent.contextMenu(tracks, { clientX: 321, button: 2 })
    fireEvent.contextMenu(workspace, { clientX: 5, button: 2 })
    expect(bridge().contextPoint()).toBeUndefined()
  })

  it('clearContextPoint forgets the point', async () => {
    const { bridge, tracks } = setup()
    withLeft(tracks)
    await screen.findByText('No comments in view.')
    fireEvent.contextMenu(tracks, { clientX: 321, button: 2 })
    bridge().clearContextPoint()
    expect(bridge().contextPoint()).toBeUndefined()
  })

  it('maps annotation-set track ids through the assembly', async () => {
    const { bridge } = setup()
    await screen.findByText('No comments in view.')
    expect(bridge().annotationSetOfTrack('annotations-set-1')).toBe('set-1')
    expect(bridge().annotationSetOfTrack('comments')).toBeUndefined()
    expect(bridge().annotationSetOfTrack('annotations-other')).toBeUndefined()
  })
})
