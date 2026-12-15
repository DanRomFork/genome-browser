// @vitest-environment jsdom
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { MemoryRouter } from 'react-router'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import type { Thread } from '../../src/api/comments'
import GenomeView from '../../src/genome/GenomeView'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The real GenomeView: the in-view list is fed by the initial region, and choosing from it opens a thread.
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

function setup() {
  const getMarkers = vi.fn(() =>
    Promise.resolve({
      threads: [
        {
          id: TID,
          sequence: 'ctgA',
          start: 10,
          end: 20,
          comment_count: 1,
          created_at: '2026-12-01T10:00:00Z',
          last_activity_at: '2026-12-01T10:00:00Z',
          preview: 'a listed comment',
          author: { display_name: 'A', deleted: false },
        },
      ],
      bins: [],
    }),
  )
  const api: Api = {
    comments: fakeComments({ getMarkers, getThread: () => Promise.resolve(loaded) }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const onOpenThread = vi.fn()
  const ui = (thread?: string) => (
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <GenomeView
            assembly={assembly}
            config={config}
            initialLocation={{ refName: 'ctgA', start: 0, end: 1000 }}
            thread={thread}
            onOpenThread={onOpenThread}
          />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>
  )
  return { ...render(ui()), ui, getMarkers, onOpenThread }
}

describe('GenomeView with the in-view list', () => {
  it('asks for the comments of the initial region and lists them', async () => {
    const { getMarkers } = setup()
    const list = await screen.findByRole('list', { name: 'Comments in view' })
    expect(list.textContent).toContain('a listed comment')
    const call = getMarkers.mock.calls.find((c) => (c as unknown[])[0] === 'GCF_000000001.1') as unknown[] | undefined
    expect(call?.slice(0, 4)).toEqual(['GCF_000000001.1', 'ctgA', 0, 1000])
  })

  it('choosing a comment calls onOpenThread, and the thread heading takes focus once it loads', async () => {
    const user = userEvent.setup()
    const { onOpenThread, rerender, ui } = setup()
    await user.click(await screen.findByRole('button', { name: /a listed comment/ }))
    expect(onOpenThread).toHaveBeenCalledWith(TID)
    rerender(ui(TID))
    const heading = await screen.findByRole('heading', { level: 4 })
    await waitFor(() => {
      expect(document.activeElement).toBe(heading)
    })
    expect(screen.queryByRole('list', { name: 'Comments in view' })).toBeNull()
  })
})
