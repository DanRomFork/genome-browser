// @vitest-environment jsdom
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Thread } from '../../src/api/comments'
import { CommentsPanel } from '../../src/comments/CommentsPanel'
import { useComments } from '../../src/comments/CommentsContext'
import { fakeAccounts, fakeComments } from '../support/fakeApi'
import { TestCommentsProvider } from '../support/commentsProvider'

const ACC = 'GCF_000000001.1'
const T1 = '11111111-1111-4111-8111-111111111111'
const WAITING = 'Post or cancel your comment to open that thread.'
const RANGE = { kind: 'range', region: { refName: 'NC_000001.1', start: 0, end: 10 } } as const
const ann = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }

const thread: Thread = {
  id: T1,
  assembly: ACC,
  sequence: 'NC_000001.1',
  start: 100,
  end: 200,
  comment_count: 1,
  created_at: '2026-12-01T10:00:00Z',
  last_activity_at: '2026-12-01T10:00:00Z',
  comments: [
    {
      id: '00000000-0000-4000-8000-000000000001',
      status: 'visible',
      body: 'the open thread body',
      author: { display_name: 'Bob', deleted: false },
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
        startDraft(RANGE)
      }}
    >
      begin
    </button>
  )
}

function renderPanel(threadId: string | undefined, getSession: () => Promise<typeof ann | undefined>) {
  const api: Api = {
    comments: fakeComments({
      getThread: () => Promise.resolve(thread),
      createThread: () => Promise.resolve({ ...thread, id: 'new-thread' }),
    }),
    accounts: fakeAccounts({ getSession }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  render(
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
              onOpenThread={vi.fn()}
              onClose={() => undefined}
              onShow={() => undefined}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  return userEvent.setup()
}

afterEach(() => {
  sessionStorage.clear()
})

describe('a draft over an open thread (?thread is set)', () => {
  it('tells the user to post or cancel first', async () => {
    const user = renderPanel(T1, () => Promise.resolve(ann))
    await screen.findByText('the open thread body')
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByText(WAITING)).toBeTruthy()
    expect(screen.queryByText('the open thread body')).toBeNull()
  })

  it('shows no such notice when no thread is open', async () => {
    const user = renderPanel(undefined, () => Promise.resolve(ann))
    await user.click(screen.getByRole('button', { name: 'begin' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(screen.queryByText(WAITING)).toBeNull()
  })

  it('after Cancel the thread shows and the notice is gone', async () => {
    const user = renderPanel(T1, () => Promise.resolve(ann))
    await user.click(screen.getByRole('button', { name: 'begin' }))
    await screen.findByText(WAITING)
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(await screen.findByText('the open thread body')).toBeTruthy()
    expect(screen.queryByText(WAITING)).toBeNull()
  })

  it('after Post the draft closes and the thread in the URL shows', async () => {
    const user = renderPanel(T1, () => Promise.resolve(ann))
    await user.click(screen.getByRole('button', { name: 'begin' }))
    await user.type(await screen.findByRole('textbox', { name: 'Comment' }), 'hello')
    await user.click(screen.getByRole('button', { name: 'Post' }))
    expect(await screen.findByText('the open thread body')).toBeTruthy()
    expect(screen.queryByText(WAITING)).toBeNull()
  })

  it('is shown while the session is still loading, with the heading', async () => {
    const user = renderPanel(T1, () => new Promise(() => undefined))
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByText(WAITING)).toBeTruthy()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1..10' })).toBeTruthy()
    expect(screen.getByText('Loading…')).toBeTruthy()
    expect(screen.queryByRole('textbox')).toBeNull()
  })

  it('is shown to a signed-out visitor too, above the sign-in link', async () => {
    const user = renderPanel(T1, () => Promise.resolve(undefined))
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByText(WAITING)).toBeTruthy()
    await waitFor(() => {
      expect(screen.getByRole('link', { name: 'Sign in to comment' })).toBeTruthy()
    })
  })
})
