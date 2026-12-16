// @vitest-environment jsdom
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, ThreadPage, ThreadSummary } from '../../src/api/comments'
import { waitText } from '../../src/account/messages'
import { ApiFailure } from '../../src/api/errors'
import { AllThreadsList } from '../../src/comments/AllThreadsList'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ACC = 'GCF_000000001.1'

function summary(n: number, over: Partial<ThreadSummary> = {}): ThreadSummary {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    sequence: 'NC_000001.1',
    start: 1000,
    end: 1400,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    preview: `preview ${String(n)}`,
    author: { display_name: `Author ${String(n)}`, deleted: false },
    ...over,
  }
}

const previews = () => [...document.querySelectorAll('.in-view-preview')].map((e) => e.textContent)

function setup(listThreads: CommentsApi['listThreads']) {
  const onOpen = vi.fn()
  const api: Api = {
    comments: fakeComments({ listThreads }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const utils = render(
    <ApiProvider api={api}>
      <TestCommentsProvider accession={ACC}>
        <AllThreadsList accession={ACC} onOpen={onOpen} />
      </TestCommentsProvider>
    </ApiProvider>,
  )
  return { onOpen, user: userEvent.setup(), ...utils }
}

const pages = (...all: ThreadPage[]) => {
  let i = 0
  return vi.fn<CommentsApi['listThreads']>(() => Promise.resolve(all[Math.min(i++, all.length - 1)]))
}

describe('AllThreadsList', () => {
  it('shows a loading status first', () => {
    setup(() => new Promise<ThreadPage>(() => undefined))
    expect(screen.getByRole('status').textContent).toContain('Loading comments')
  })

  it('asks for the first page of the accession without a cursor, and lists in server order', async () => {
    const listThreads = pages({ threads: [summary(3), summary(1), summary(2)] })
    setup(listThreads)
    await screen.findByRole('list', { name: 'All comments on this genome' })
    expect(previews()).toEqual(['preview 3', 'preview 1', 'preview 2'])
    expect(listThreads).toHaveBeenCalledTimes(1)
    expect(listThreads.mock.calls[0][0]).toBe(ACC)
    expect(listThreads.mock.calls[0][1]).toEqual({})
    expect(screen.queryByRole('button', { name: 'Load more' })).toBeNull()
  })

  it('shows the location (1-based) and the last activity as a <time> element', async () => {
    setup(pages({ threads: [summary(1, { last_activity_at: '2026-12-05T08:30:00Z', comment_count: 3 })] }))
    const item = (await screen.findAllByRole('listitem'))[0]
    expect(item.textContent).toContain('NC_000001.1:1,001..1,400')
    expect(item.textContent).toContain('3 comments')
    const time = item.querySelector('time')
    expect(time?.getAttribute('datetime')).toBe('2026-12-05T08:30:00Z')
    expect(time?.textContent).not.toBe('')
  })

  it('says so when the genome has no comments', async () => {
    setup(pages({ threads: [] }))
    expect(await screen.findByText('No comments on this genome yet.')).toBeTruthy()
    expect(screen.queryByRole('list')).toBeNull()
  })

  it('Load more sends the cursor, appends the page and hides the button on the last page', async () => {
    const listThreads = pages(
      { threads: [summary(1), summary(2)], next_cursor: 'c1' },
      { threads: [summary(3)], next_cursor: 'c2' },
      { threads: [summary(4)] },
    )
    const { user } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2', 'preview 3'])
    })
    expect(listThreads.mock.calls[1][1]).toEqual({ cursor: 'c1' })
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2', 'preview 3', 'preview 4'])
    })
    expect(listThreads.mock.calls[2][1]).toEqual({ cursor: 'c2' })
    expect(screen.queryByRole('button', { name: 'Load more' })).toBeNull()
    expect(listThreads).toHaveBeenCalledTimes(3)
  })

  it('while loading the button is aria-disabled and reads "Loading…"; a second click sends no second request', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce(
        () =>
          new Promise<ThreadPage>((r) => {
            resolve = r
          }),
      )
    const { user } = setup(listThreads)
    const button = await screen.findByRole('button', { name: 'Load more' })
    await user.dblClick(button)
    const busy = await screen.findByRole('button', { name: 'Loading…' })
    expect(busy.getAttribute('aria-disabled')).toBe('true')
    await user.click(busy)
    expect(listThreads).toHaveBeenCalledTimes(2)
    resolve({ threads: [summary(2)] })
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2'])
    })
    expect(listThreads).toHaveBeenCalledTimes(2)
  })

  it('a failed Load more keeps the items, focuses an alert, and the same button retries with the same cursor', async () => {
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockRejectedValueOnce(new ApiFailure(503, 'down'))
      .mockResolvedValueOnce({ threads: [summary(2)] })
    const { user } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe('Could not load more comments.')
    expect(document.activeElement).toBe(alert)
    expect(previews()).toEqual(['preview 1'])
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2'])
    })
    expect(listThreads.mock.calls[1][1]).toEqual({ cursor: 'c1' })
    expect(listThreads.mock.calls[2][1]).toEqual({ cursor: 'c1' })
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('a 429 on Load more says to wait, keeps the items and offers Retry', async () => {
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockRejectedValueOnce(new ApiFailure(429, 'slow', 'rate_limited', { retryAfter: 30 }))
    const { user } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(`Too many requests. Try again in ${waitText(30)}.`)
    expect(previews()).toEqual(['preview 1'])
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy()
  })

  it.each([400, 404])(
    'a %i on Load more restarts from the first page with a notice instead of retrying the cursor',
    async (status) => {
      const listThreads = vi
        .fn<CommentsApi['listThreads']>()
        .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
        .mockRejectedValueOnce(new ApiFailure(status, 'bad cursor'))
        .mockResolvedValueOnce({ threads: [summary(7), summary(1)], next_cursor: 'c7' })
      const { user } = setup(listThreads)
      await user.click(await screen.findByRole('button', { name: 'Load more' }))
      await waitFor(() => {
        expect(previews()).toEqual(['preview 7', 'preview 1'])
      })
      expect(listThreads.mock.calls[2][1]).toEqual({})
      expect(screen.getByText('The list changed while you were reading it. Showing it from the start.')).toBeTruthy()
      expect(screen.queryByRole('alert')).toBeNull()
      expect(screen.getByRole('button', { name: 'Load more' })).toBeTruthy()
    },
  )

  it('says how many comments a middle page added, and that all are loaded on the last page', async () => {
    const { user } = setup(
      pages(
        { threads: [summary(1)], next_cursor: 'c1' },
        { threads: [summary(2), summary(3)], next_cursor: 'c2' },
        { threads: [summary(4)] },
      ),
    )
    const live = () => document.querySelector('.visually-hidden')?.textContent
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(live()).toBe('Loaded 2 more comments.')
    })
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(live()).toBe('Loaded 1 more comment. All comments loaded.')
    })
    expect(document.querySelector('.visually-hidden')?.getAttribute('role')).toBe('status')
  })

  it('focus stays on the button while loading, and lands on the status when the button goes away', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce(
        () =>
          new Promise<ThreadPage>((r) => {
            resolve = r
          }),
      )
    const { user } = setup(listThreads)
    const button = await screen.findByRole('button', { name: 'Load more' })
    button.focus()
    await user.keyboard('{Enter}')
    const busy = await screen.findByRole('button', { name: 'Loading…' })
    expect(document.activeElement).toBe(busy)
    resolve({ threads: [summary(2)] })
    await waitFor(() => {
      expect(screen.queryByRole('button', { name: /Load more|Loading/ })).toBeNull()
    })
    expect(document.activeElement).toBe(document.querySelector('.visually-hidden'))
  })

  it('focus is not moved when the button did not have it on the last page', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce(
        () =>
          new Promise<ThreadPage>((r) => {
            resolve = r
          }),
      )
    const { user } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    ;(document.activeElement as HTMLElement).blur()
    resolve({ threads: [summary(2)] })
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2'])
    })
    expect(document.activeElement).not.toBe(document.querySelector('.visually-hidden'))
  })

  it('the list is aria-busy only while a page loads', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce(
        () =>
          new Promise<ThreadPage>((r) => {
            resolve = r
          }),
      )
    const { user } = setup(listThreads)
    const list = await screen.findByRole('list', { name: 'All comments on this genome' })
    expect(list.getAttribute('aria-busy')).toBe('false')
    await user.click(screen.getByRole('button', { name: 'Load more' }))
    expect(list.getAttribute('aria-busy')).toBe('true')
    resolve({ threads: [summary(2)] })
    await waitFor(() => {
      expect(list.getAttribute('aria-busy')).toBe('false')
    })
  })

  it('a page that arrives after the list unmounted is ignored', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    const errors = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce(
        () =>
          new Promise<ThreadPage>((r) => {
            resolve = r
          }),
      )
    const { user, unmount } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    unmount()
    resolve({ threads: [summary(2)] })
    await new Promise((r) => setTimeout(r, 20))
    expect(errors).not.toHaveBeenCalled()
    expect(listThreads).toHaveBeenCalledTimes(2)
    errors.mockRestore()
  })

  it('a failed first page shows an alert; Retry fetches again and shows the list', async () => {
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockRejectedValueOnce(new ApiFailure(0, 'offline'))
      .mockResolvedValueOnce({ threads: [summary(1)] })
    const { user } = setup(listThreads)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the comments.')
    await user.click(within(alert).getByRole('button', { name: 'Retry' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1'])
    })
    expect(listThreads).toHaveBeenCalledTimes(2)
  })

  it('drops a thread that comes again on a later page, keeping its first place', async () => {
    const { user } = setup(
      pages({ threads: [summary(1), summary(2)], next_cursor: 'c1' }, { threads: [summary(2), summary(3)] }),
    )
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2', 'preview 3'])
    })
  })

  it('shown again (unmounted and mounted), it loads the first page fresh, without the appended pages', async () => {
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockResolvedValueOnce({ threads: [summary(2)] })
      .mockResolvedValueOnce({ threads: [summary(9), summary(1)], next_cursor: 'c9' })
    const first = setup(listThreads)
    await first.user.click(await screen.findByRole('button', { name: 'Load more' }))
    await waitFor(() => {
      expect(previews()).toEqual(['preview 1', 'preview 2'])
    })
    first.unmount()
    setup(listThreads)
    await waitFor(() => {
      expect(previews()).toEqual(['preview 9', 'preview 1'])
    })
    expect(listThreads.mock.calls[2][1]).toEqual({})
    expect(screen.getByRole('button', { name: 'Load more' })).toBeTruthy()
  })

  it('a remount while a page is loading aborts that page and the new list ignores it', async () => {
    let resolve: (p: ThreadPage) => void = () => undefined
    let signal: AbortSignal | undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce((_a, _p, s) => {
        signal = s
        return new Promise<ThreadPage>((r) => {
          resolve = r
        })
      })
      .mockResolvedValueOnce({ threads: [summary(5)] })
    const first = setup(listThreads)
    await first.user.click(await screen.findByRole('button', { name: 'Load more' }))
    first.unmount()
    expect(signal?.aborted).toBe(true)
    setup(listThreads)
    await waitFor(() => {
      expect(previews()).toEqual(['preview 5'])
    })
    resolve({ threads: [summary(2)] })
    await new Promise((r) => setTimeout(r, 20))
    expect(previews()).toEqual(['preview 5'])
  })

  it('aborts a page request that is running when the list unmounts', async () => {
    let signal: AbortSignal | undefined
    const listThreads = vi
      .fn<CommentsApi['listThreads']>()
      .mockResolvedValueOnce({ threads: [summary(1)], next_cursor: 'c1' })
      .mockImplementationOnce((_a, _p, s) => {
        signal = s
        return new Promise<ThreadPage>(() => undefined)
      })
    const { user, unmount } = setup(listThreads)
    await user.click(await screen.findByRole('button', { name: 'Load more' }))
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })

  it('aborts the first page request on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = setup((_a, _p, s) => {
      signal = s
      return new Promise<ThreadPage>(() => undefined)
    })
    unmount()
    expect(signal?.aborted).toBe(true)
  })

  it('shows hostile text literally: no elements are made from it', async () => {
    const evil = '<img src=x onerror=alert(1)><script>alert(2)</script><a href="http://evil">x</a>'
    setup(
      pages({
        threads: [
          summary(1, {
            preview: evil,
            feature_label: evil,
            author: { display_name: evil, deleted: false },
          }),
        ],
      }),
    )
    const list = await screen.findByRole('list', { name: 'All comments on this genome' })
    expect(list.querySelector('img, script, a')).toBeNull()
    expect(list.querySelector('.in-view-preview')?.textContent).toBe(evil)
    expect(list.querySelector('.in-view-label')?.textContent).toBe(evil)
    expect(list.querySelector('.comment-author')?.textContent).toBe(evil)
  })

  it('choosing a row opens that thread', async () => {
    const { user, onOpen } = setup(pages({ threads: [summary(1), summary(2)] }))
    await user.click(await screen.findByRole('button', { name: /preview 2/ }))
    expect(onOpen).toHaveBeenCalledExactlyOnceWith(summary(2).id)
  })
})

describe('AllThreadsList previews are plain text', () => {
  it('shows Markdown syntax literally', async () => {
    setup(pages({ threads: [summary(1, { preview: '**bold** `c` [l](https://e.org)' })] }))
    const el = await screen.findByText('**bold** `c` [l](https://e.org)')
    expect(el.querySelector('strong, code, a')).toBeNull()
    expect(document.querySelector('strong, code, a[href^="https"]')).toBeNull()
  })
})
