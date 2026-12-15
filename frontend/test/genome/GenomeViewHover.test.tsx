// @vitest-environment jsdom
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { CommentsBridge } from '../../src/comments/bridge'
import { MemoryRouter } from 'react-router'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import type { Thread } from '../../src/api/comments'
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
const TID = '33333333-3333-4333-8333-333333333333'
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
const loaded: Thread = {
  id: TID,
  assembly: assembly.accession,
  sequence: 'ctgA',
  start: 10,
  end: 20,
  comment_count: 1,
  created_at: '2026-12-01T10:00:00Z',
  last_activity_at: '2026-12-01T10:00:00Z',
  comments: [
    {
      id: '00000000-0000-4000-8000-000000000001',
      status: 'visible',
      body: 'hello',
      author: { display_name: 'A', deleted: false },
      revision: 1,
      created_at: '2026-12-01T10:00:00Z',
      mine: false,
    },
  ],
}

const SUMMARY = {
  id: TID,
  sequence: 'ctgA',
  start: 10,
  end: 20,
  comment_count: 2,
  created_at: '2026-12-01T10:00:00Z',
  last_activity_at: '2026-12-01T10:00:00Z',
  preview: 'hover me <img src=x onerror=alert(1)>',
  author: { display_name: 'Hovia', deleted: false },
}

function setup() {
  const api: Api = {
    comments: fakeComments({
      getMarkers: () => Promise.resolve({ threads: [SUMMARY], bins: [] }),
      getThread: () => Promise.resolve(loaded),
    }),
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
  return { workspace, bridge }
}

/**
 * A stand-in for the comments track's drawn area (jsdom has no layout, so JBrowse draws no tracks): an element with the
 * test id JBrowse gives the track container. Pointer moves over it keep the preview.
 */
function commentsTrack(workspace: Element): Element {
  const testId = `trackRenderingContainer-${captured.viewId ?? 'unknown'}-comments`
  const existing = workspace.querySelector(`[data-testid="${testId}"]`)
  if (existing) return existing
  const track = document.createElement('div')
  track.setAttribute('data-testid', testId)
  const inner = document.createElement('canvas')
  track.append(inner)
  workspace.append(track)
  return track
}

// The bridge's markers() is what fills the summary cache (it is what the comments track calls).
async function fill(bridge: CommentsBridge) {
  await bridge.markers({ refName: 'ctgA', start: 0, end: 1000 })
}

describe('GenomeView marker hover preview', () => {
  it('shows the cached summary after a hover and the next pointer move, as text', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    await fill(bridge())
    act(() => {
      bridge().hover(TID)
    })
    expect(screen.queryByRole('tooltip')).toBeNull()
    fireEvent.pointerMove(commentsTrack(workspace).firstElementChild ?? workspace, { clientX: 100, clientY: 50 })
    const tip = await screen.findByRole('tooltip')
    expect(tip.textContent).toContain('hover me <img src=x onerror=alert(1)>')
    expect(tip.textContent).toContain('Hovia')
    expect(tip.textContent).toContain('2 comments')
    expect(tip.querySelector('img')).toBeNull()
  })

  it('hides when the hover ends, and when the pointer leaves the workspace', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    await fill(bridge())
    act(() => {
      bridge().hover(TID)
    })
    fireEvent.pointerMove(commentsTrack(workspace).firstElementChild ?? workspace, { clientX: 100, clientY: 50 })
    await screen.findByRole('tooltip')
    act(() => {
      bridge().hover(undefined)
    })
    expect(screen.queryByRole('tooltip')).toBeNull()

    act(() => {
      bridge().hover(TID)
    })
    fireEvent.pointerMove(commentsTrack(workspace).firstElementChild ?? workspace, { clientX: 100, clientY: 50 })
    await screen.findByRole('tooltip')
    fireEvent.pointerLeave(workspace)
    await waitFor(() => {
      expect(screen.queryByRole('tooltip')).toBeNull()
    })
  })

  it('hides when the pointer moves off the comments track (JBrowse may not report leaving the marker)', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    await fill(bridge())
    act(() => {
      bridge().hover(TID)
    })
    fireEvent.pointerMove(commentsTrack(workspace).firstElementChild ?? workspace, { clientX: 100, clientY: 50 })
    await screen.findByRole('tooltip')
    fireEvent.pointerMove(workspace, { clientX: 100, clientY: 10 })
    await waitFor(() => {
      expect(screen.queryByRole('tooltip')).toBeNull()
    })
  })

  it('hides when the wheel scrolls or zooms the view under the pointer', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    await fill(bridge())
    act(() => {
      bridge().hover(TID)
    })
    fireEvent.pointerMove(commentsTrack(workspace).firstElementChild ?? workspace, { clientX: 100, clientY: 50 })
    await screen.findByRole('tooltip')
    fireEvent.wheel(commentsTrack(workspace), { deltaY: 100 })
    await waitFor(() => {
      expect(screen.queryByRole('tooltip')).toBeNull()
    })
  })

  it('shows nothing for a thread that is not in the cache', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    act(() => {
      bridge().hover('99999999-9999-4999-8999-999999999999')
    })
    fireEvent.pointerMove(workspace, { clientX: 100, clientY: 50 })
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('pointer moves without a hover show nothing, even for a cached thread', async () => {
    const { workspace, bridge } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    await fill(bridge())
    fireEvent.pointerMove(workspace, { clientX: 100, clientY: 50 })
    expect(screen.queryByRole('tooltip')).toBeNull()
  })
})
