// @vitest-environment jsdom
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Thread, ThreadSummary } from '../../src/api/comments'
import { CommentsPanel } from '../../src/comments/CommentsPanel'
import { useComments } from '../../src/comments/CommentsContext'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ACC = 'GCF_000000001.1'
const T1 = '00000000-0000-4000-8000-000000000001'
const ann = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }

function summary(n: number): ThreadSummary {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    sequence: 'NC_000001.1',
    start: 10,
    end: 20,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    preview: `preview ${String(n)}`,
    author: { display_name: 'Someone', deleted: false },
  }
}

const thread: Thread = {
  id: T1,
  assembly: ACC,
  sequence: 'NC_000001.1',
  start: 10,
  end: 20,
  comment_count: 1,
  created_at: '2026-12-01T10:00:00Z',
  last_activity_at: '2026-12-01T10:00:00Z',
  comments: [
    {
      id: '00000000-0000-4000-8000-0000000000aa',
      status: 'visible',
      body: 'the body',
      author: { display_name: 'A', deleted: false },
      revision: 1,
      created_at: '2026-12-01T10:00:00Z',
      mine: false,
    },
  ],
}

function Starter() {
  const { startDraft } = useComments()
  return (
    <button
      onClick={() => {
        startDraft({ kind: 'range', region: { refName: 'NC_000001.1', start: 0, end: 10 } })
      }}
    >
      begin
    </button>
  )
}

function Host({ api }: { api: Api }) {
  // The URL's thread parameter, as the genome page owns it.
  const [threadId, setThreadId] = useState<string>()
  return (
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <TestCommentsProvider accession={ACC}>
            <Starter />
            <CommentsPanel
              threadId={threadId}
              accession={ACC}
              sequences={[{ name: 'NC_000001.1', length: 5000, aliases: ['1'] }]}
              region={{ refName: 'NC_000001.1', start: 0, end: 5000 }}
              focusHeading={false}
              onFocused={() => undefined}
              onOpenThread={setThreadId}
              onClose={() => {
                setThreadId(undefined)
              }}
              onShow={() => undefined}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>
  )
}

function setup(comments: Partial<CommentsApi> = {}) {
  const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve({ threads: [summary(1)], bins: [] }))
  const listThreads = vi.fn<CommentsApi['listThreads']>(() =>
    Promise.resolve({ threads: [{ ...summary(1), preview: 'one' }, summary(2)] }),
  )
  const api: Api = {
    comments: fakeComments({ getMarkers, listThreads, getThread: () => Promise.resolve(thread), ...comments }),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(ann) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  render(<Host api={api} />)
  return { user: userEvent.setup(), getMarkers, listThreads }
}

const inView = () => screen.getByRole('button', { name: 'In view' })
const all = () => screen.getByRole('button', { name: 'All comments' })

afterEach(() => {
  sessionStorage.clear()
})

describe('the comments panel view switch', () => {
  it('is a labelled group of two buttons, "In view" pressed by default, with the in-view list shown', async () => {
    const { listThreads } = setup()
    expect(screen.getByRole('group', { name: 'Comments to list' })).toBeTruthy()
    expect(inView().getAttribute('aria-pressed')).toBe('true')
    expect(all().getAttribute('aria-pressed')).toBe('false')
    expect(await screen.findByRole('list', { name: 'Comments in view' })).toBeTruthy()
    expect(screen.queryByRole('list', { name: 'All comments on this genome' })).toBeNull()
    expect(listThreads).not.toHaveBeenCalled()
  })

  it('"All comments" shows the genome list instead and switching back returns the in-view list', async () => {
    const { user, listThreads } = setup()
    await user.click(all())
    expect(await screen.findByRole('list', { name: 'All comments on this genome' })).toBeTruthy()
    expect(screen.queryByRole('list', { name: 'Comments in view' })).toBeNull()
    expect(all().getAttribute('aria-pressed')).toBe('true')
    expect(inView().getAttribute('aria-pressed')).toBe('false')
    expect(listThreads.mock.calls[0][0]).toBe(ACC)
    await user.click(inView())
    expect(await screen.findByRole('list', { name: 'Comments in view' })).toBeTruthy()
    expect(screen.queryByRole('list', { name: 'All comments on this genome' })).toBeNull()
  })

  it('is reachable and operable by keyboard', async () => {
    const { user } = setup()
    await user.tab()
    // The test starter button comes first; the switch follows.
    while (document.activeElement !== inView()) await user.tab()
    await user.tab()
    expect(document.activeElement).toBe(all())
    await user.keyboard('{Enter}')
    expect(await screen.findByRole('list', { name: 'All comments on this genome' })).toBeTruthy()
    expect(all().getAttribute('aria-pressed')).toBe('true')
    await user.keyboard('[ShiftLeft>][Tab][/ShiftLeft]')
    expect(document.activeElement).toBe(inView())
    await user.keyboard(' ')
    expect(await screen.findByRole('list', { name: 'Comments in view' })).toBeTruthy()
  })

  it('in-view rows have no <time>; all-comments rows do', async () => {
    const { user } = setup()
    await screen.findByRole('list', { name: 'Comments in view' })
    expect(document.querySelector('time')).toBeNull()
    await user.click(all())
    await screen.findByRole('list', { name: 'All comments on this genome' })
    expect(document.querySelectorAll('time')).toHaveLength(2)
  })

  it('the choice survives opening a thread from the list and closing it again', async () => {
    const { user } = setup()
    await user.click(all())
    await user.click(await screen.findByRole('button', { name: /preview 2/ }))
    expect(await screen.findByText('the body')).toBeTruthy()
    expect(screen.queryByRole('group', { name: 'Comments to list' })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Close' }))
    expect(await screen.findByRole('list', { name: 'All comments on this genome' })).toBeTruthy()
    expect(all().getAttribute('aria-pressed')).toBe('true')
  })

  it('opening a thread from the in-view list keeps "In view" after closing', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: /preview 1/ }))
    await screen.findByText('the body')
    await user.click(screen.getByRole('button', { name: 'Close' }))
    expect(await screen.findByRole('list', { name: 'Comments in view' })).toBeTruthy()
    expect(inView().getAttribute('aria-pressed')).toBe('true')
  })

  it('a new comment draft still replaces the lists, in either view, and Cancel brings the view back', async () => {
    const { user } = setup()
    await user.click(all())
    await screen.findByRole('list', { name: 'All comments on this genome' })
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByRole('textbox', { name: 'Comment' })).toBeTruthy()
    expect(screen.queryByRole('list', { name: 'All comments on this genome' })).toBeNull()
    expect(screen.queryByRole('group', { name: 'Comments to list' })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => {
      expect(all().getAttribute('aria-pressed')).toBe('true')
    })
    expect(await screen.findByRole('list', { name: 'All comments on this genome' })).toBeTruthy()
  })
})
