// @vitest-environment jsdom
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Markers, Thread, ThreadSummary } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { CommentsProvider, useComments } from '../../src/comments/CommentsContext'
import { InViewList } from '../../src/comments/InViewList'
import { SummaryCache } from '../../src/comments/markers'
import { NewThreadForm } from '../../src/comments/NewThreadForm'
import { ThreadView } from '../../src/comments/ThreadView'
import { fakeViewState } from '../support/commentsProvider'
import { ann } from '../support/renderAt'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ACC = 'GCF_000000001.1'
const T1 = '11111111-1111-4111-8111-111111111111'
const NEW = '22222222-2222-4222-8222-222222222222'
const SEQS = [{ name: 'NC_000001.1', length: 5000, aliases: ['1'] }]
const REGION = { refName: 'NC_000001.1', start: 0, end: 5000 }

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

function thread(id: string, body: string): Thread {
  return {
    id,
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
        body,
        author: { display_name: 'A', deleted: false },
        revision: 1,
        created_at: '2026-12-01T10:00:00Z',
        mine: false,
      },
    ],
  }
}

const reload = vi.fn()
const summaries = new SummaryCache()
const viewState = fakeViewState(reload)

function Tools() {
  const { refresh, startDraft, draft } = useComments()
  return (
    <>
      <button onClick={refresh}>refresh</button>
      <button
        onClick={() => {
          startDraft({ kind: 'range', region: { refName: 'NC_000001.1', start: 10, end: 20 } })
        }}
      >
        start
      </button>
      {draft !== undefined && <NewThreadForm draft={draft} sequences={SEQS} onOpenThread={onOpenThread} />}
    </>
  )
}
const onOpenThread = vi.fn()

function setup(comments: Partial<CommentsApi>) {
  const api: Api = {
    comments: fakeComments(comments),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(ann) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const utils = render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <CommentsProvider accession={ACC} viewState={viewState} summaries={summaries}>
            <Tools />
            <InViewList accession={ACC} region={REGION} onOpen={() => undefined} />
            <ThreadView
              threadId={T1}
              accession={ACC}
              focusHeading={false}
              onFocused={() => undefined}
              onClose={() => undefined}
              onShow={() => undefined}
            />
          </CommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  return { user: userEvent.setup(), unmount: utils.unmount }
}

const previews = () => [...document.querySelectorAll('.in-view-preview')].map((e) => e.textContent)

beforeEach(() => {
  reload.mockClear()
  onOpenThread.mockClear()
  summaries.clear()
})
afterEach(() => {
  vi.restoreAllMocks()
})

describe('refreshing after a write', () => {
  it('refresh() makes the in-view list and the open thread fetch again and show the new answers', async () => {
    let round = 0
    const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => {
      round += 1
      const answer: Markers = { threads: round === 1 ? [summary(1)] : [summary(1), summary(2)], bins: [] }
      return Promise.resolve(answer)
    })
    const getThread = vi.fn<CommentsApi['getThread']>(() => Promise.resolve(thread(T1, `body ${String(round)}`)))
    const { user } = setup({ getMarkers, getThread })
    await screen.findByRole('list', { name: 'Comments in view' })
    await screen.findByText('body 1')
    expect(previews()).toEqual(['preview 1'])
    expect(getMarkers).toHaveBeenCalledTimes(1)
    expect(getThread).toHaveBeenCalledTimes(1)

    await user.click(screen.getByRole('button', { name: 'refresh' }))

    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2'])
    })
    await screen.findByText('body 2')
    expect(getMarkers).toHaveBeenCalledTimes(2)
    expect(getThread).toHaveBeenCalledTimes(2)
    expect(getThread.mock.calls[1]?.[0]).toBe(T1)
    expect(reload).toHaveBeenCalledTimes(1)
  })

  it('refresh() empties the summary cache', async () => {
    const { user } = setup({
      getMarkers: () => Promise.resolve({ threads: [], bins: [] }),
      getThread: () => Promise.resolve(thread(T1, 'x')),
    })
    summaries.set(summary(9))
    await user.click(screen.getByRole('button', { name: 'refresh' }))
    expect(summaries.size).toBe(0)
  })

  describe('posting a new thread', () => {
    async function openForm(createThread: CommentsApi['createThread']) {
      const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve({ threads: [], bins: [] }))
      const getThread = vi.fn<CommentsApi['getThread']>(() => Promise.resolve(thread(T1, 'x')))
      const ctx = setup({ getMarkers, getThread, createThread })
      await screen.findByText('No comments in view.')
      await screen.findByText('x')
      await ctx.user.click(screen.getByRole('button', { name: 'start' }))
      await screen.findByRole('textbox', { name: 'Comment' })
      fireEvent.change(screen.getByRole('textbox', { name: 'Comment' }), { target: { value: 'hello' } })
      return { ...ctx, getMarkers, getThread }
    }

    it('a success refreshes (cache, track, list, thread) and opens the new thread', async () => {
      const createThread = vi.fn<CommentsApi['createThread']>(() => Promise.resolve(thread(NEW, 'hello')))
      const { user, getMarkers, getThread } = await openForm(createThread)
      summaries.set(summary(9))
      await user.click(screen.getByRole('button', { name: 'Post' }))
      await waitFor(() => {
        expect(onOpenThread).toHaveBeenCalledWith(NEW)
      })
      expect(reload).toHaveBeenCalledTimes(1)
      expect(summaries.size).toBe(0)
      await waitFor(() => {
        expect(getMarkers).toHaveBeenCalledTimes(2)
        expect(getThread).toHaveBeenCalledTimes(2)
      })
    })

    it.each([400, 401, 403, 409, 410, 429, 500, 503])('a %i failure does not refresh', async (status) => {
      const createThread = vi.fn<CommentsApi['createThread']>(() => Promise.reject(new ApiFailure(status, 'no')))
      const { user, getMarkers, getThread } = await openForm(createThread)
      summaries.set(summary(9))
      await user.click(screen.getByRole('button', { name: 'Post' }))
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(1)
      })
      await act(async () => {
        await Promise.resolve()
      })
      expect(reload).not.toHaveBeenCalled()
      expect(summaries.size).toBe(1)
      expect(onOpenThread).not.toHaveBeenCalled()
      expect(getMarkers).toHaveBeenCalledTimes(1)
      expect(getThread).toHaveBeenCalledTimes(1)
    })

    it('a post that resolves after everything unmounted clears the cache but does not reload the track', async () => {
      let resolve: (t: Thread) => void = () => undefined
      const createThread = vi.fn<CommentsApi['createThread']>(
        () =>
          new Promise<Thread>((r) => {
            resolve = r
          }),
      )
      const { user, unmount } = await openForm(createThread)
      summaries.set(summary(9))
      await user.click(screen.getByRole('button', { name: 'Post' }))
      expect(createThread).toHaveBeenCalledTimes(1)
      unmount()
      await act(async () => {
        resolve(thread(NEW, 'hello'))
        await Promise.resolve()
      })
      expect(reload).not.toHaveBeenCalled()
      expect(summaries.size).toBe(0)
      expect(onOpenThread).not.toHaveBeenCalled()
    })

    it('a network failure does not refresh either', async () => {
      const createThread = vi.fn<CommentsApi['createThread']>(() => Promise.reject(new TypeError('Failed to fetch')))
      const { user } = await openForm(createThread)
      await user.click(screen.getByRole('button', { name: 'Post' }))
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(1)
      })
      await act(async () => {
        await Promise.resolve()
      })
      expect(reload).not.toHaveBeenCalled()
      expect(onOpenThread).not.toHaveBeenCalled()
    })

    it('a failure followed by a successful retry refreshes once', async () => {
      const createThread = vi
        .fn<CommentsApi['createThread']>()
        .mockRejectedValueOnce(new ApiFailure(503, 'later'))
        .mockResolvedValueOnce(thread(NEW, 'hello'))
      const { user } = await openForm(createThread)
      await user.click(screen.getByRole('button', { name: 'Post' }))
      await screen.findByRole('alert')
      expect(reload).not.toHaveBeenCalled()
      await user.click(screen.getByRole('button', { name: 'Post' }))
      await waitFor(() => {
        expect(onOpenThread).toHaveBeenCalledWith(NEW)
      })
      expect(reload).toHaveBeenCalledTimes(1)
    })
  })
})
