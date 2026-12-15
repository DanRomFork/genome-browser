// @vitest-environment jsdom
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { CommentsBridge } from '../../src/comments/bridge'
import { MemoryRouter } from 'react-router'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import type { CommentsApi, Thread } from '../../src/api/comments'
import GenomeView from '../../src/genome/GenomeView'
import { ann } from '../support/renderAt'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The real GenomeView and plugin; the plugin factory is wrapped only to capture the bridge JBrowse would call, so the
// test can report a hover the way the comments display does (that path is covered in commentsPlugin.test.ts).
const captured: { bridge?: CommentsBridge } = {}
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

const created: Thread = { ...loaded, id: '44444444-4444-4444-8444-444444444444', start: 99, end: 120 }
const HERE = '/?assembly=GCF_000000001.1&loc=ctgA%3A1..1000'
const range = { refName: 'ctgA', start: 99, end: 120 }

function setup(createThread: CommentsApi['createThread'] = () => Promise.resolve(created), signedIn = true) {
  const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve({ threads: [], bins: [] }))
  const api: Api = {
    comments: fakeComments({ getMarkers, getThread: () => Promise.resolve(loaded), createThread }),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(signedIn ? ann : undefined) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const onOpenThread = vi.fn()
  render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[HERE]}>
          <GenomeView
            assembly={assembly}
            config={config}
            initialLocation={{ refName: 'ctgA', start: 0, end: 1000 }}
            thread={undefined}
            onOpenThread={onOpenThread}
          />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  const bridge = (): CommentsBridge => {
    if (!captured.bridge) throw new Error('no bridge')
    return captured.bridge
  }
  return { bridge, getMarkers, onOpenThread, user: userEvent.setup() }
}

beforeEach(() => {
  captured.bridge = undefined
  sessionStorage.clear()
})

describe('GenomeView rubber-band drafts', () => {
  it('the bridge starts drafts: a range opens the form in the panel with the exact 1-based location', async () => {
    const { bridge } = setup()
    await screen.findByText('No comments in view.')
    act(() => {
      bridge().startDraft({ kind: 'range', region: range })
    })
    expect(await screen.findByRole('heading', { name: 'Comment on ctgA:100..120' })).toBeTruthy()
    expect(await screen.findByRole('textbox', { name: 'Comment' })).toBeTruthy()
  })

  it('a signed-out visitor sees "Sign in to comment" with a link', async () => {
    const { bridge } = setup(undefined, false)
    await screen.findByText('No comments in view.')
    act(() => {
      bridge().startDraft({ kind: 'range', region: range })
    })
    const link = await screen.findByRole('link', { name: 'Sign in to comment' })
    expect(link.getAttribute('href')).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
  })

  it('the bridge handed out later (after a re-render) still starts drafts', async () => {
    const { bridge, user } = setup()
    await screen.findByText('No comments in view.')
    const first = bridge()
    act(() => {
      first.startDraft({ kind: 'range', region: range })
    })
    await screen.findByRole('textbox', { name: 'Comment' })
    fireEvent.change(screen.getByRole('textbox', { name: 'Comment' }), { target: { value: 'typing' } })
    expect(await screen.findByDisplayValue('typing')).toBeTruthy()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    act(() => {
      bridge().startDraft({ kind: 'range', region: { refName: 'ctgA', start: 5, end: 6 } })
    })
    expect(await screen.findByRole('heading', { name: 'Comment on ctgA:6..6' })).toBeTruthy()
  })

  it('posting opens the new thread and refetches the markers', async () => {
    const createThread = vi.fn<CommentsApi['createThread']>(() => Promise.resolve(created))
    const { bridge, user, getMarkers, onOpenThread } = setup(createThread)
    await screen.findByText('No comments in view.')
    expect(getMarkers).toHaveBeenCalledTimes(1)
    act(() => {
      bridge().startDraft({ kind: 'range', region: range })
    })
    fireEvent.change(await screen.findByRole('textbox', { name: 'Comment' }), { target: { value: 'hi' } })
    await user.click(screen.getByRole('button', { name: 'Post' }))
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledWith(created.id)
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'ctgA', start: 99, end: 120, body: 'hi' })
    await waitFor(() => {
      expect(getMarkers.mock.calls.length).toBeGreaterThanOrEqual(2)
    })
  })
})
