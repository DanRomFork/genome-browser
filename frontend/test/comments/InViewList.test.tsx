// @vitest-environment jsdom
import { act, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Markers, ThreadSummary } from '../../src/api/comments'
import type { Region } from '../../src/genome/location'
import { ApiFailure } from '../../src/api/errors'
import { InViewList } from '../../src/comments/InViewList'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const REGION = { refName: 'NC_000001.1', start: 0, end: 1000 }

function summary(n: number, over: Partial<ThreadSummary> = {}): ThreadSummary {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    sequence: 'NC_000001.1',
    start: 10,
    end: 20,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    preview: `preview ${String(n)}`,
    author: { display_name: `Author ${String(n)}`, deleted: false },
    ...over,
  }
}

function renderList(getMarkers: CommentsApi['getMarkers']) {
  const onOpen = vi.fn()
  const element = (region: Region) => (
    <ApiProvider api={api}>
      <TestCommentsProvider accession="GCF_000000001.1">
        <InViewList accession="GCF_000000001.1" region={region} onOpen={onOpen} />
      </TestCommentsProvider>
    </ApiProvider>
  )
  const api: Api = {
    comments: fakeComments({ getMarkers }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const utils = render(element(REGION))
  return {
    ...utils,
    onOpen,
    moveTo: (region: Region) => {
      utils.rerender(element(region))
    },
  }
}

const serve = (m: Markers) => () => Promise.resolve(m)

describe('InViewList', () => {
  it('shows a loading status first', () => {
    renderList(() => new Promise<Markers>(() => undefined))
    expect(screen.getByRole('status').textContent).toContain('Loading comments in view')
  })

  it('shows "No comments in view." when there are no threads and no bins', async () => {
    renderList(serve({ threads: [], bins: [] }))
    expect(await screen.findByText('No comments in view.')).toBeTruthy()
    expect(screen.queryByRole('list')).toBeNull()
  })

  it('bins: the sum of the counts and a zoom hint, no list', async () => {
    renderList(
      serve({
        threads: [],
        bins: [
          { start: 0, end: 500, count: 3 },
          { start: 500, end: 1000, count: 4 },
        ],
      }),
    )
    expect((await screen.findByRole('status')).textContent).toBe('7 comments in view. Zoom in to list them.')
    expect(screen.queryByRole('list')).toBeNull()
  })

  it('lists threads in server order, each a button', async () => {
    renderList(serve({ threads: [summary(3), summary(1), summary(2)], bins: [] }))
    const list = await screen.findByRole('list', { name: 'Comments in view' })
    const items = within(list).getAllByRole('button')
    expect(items.map((b) => b.querySelector('.in-view-preview')?.textContent)).toEqual([
      'preview 3',
      'preview 1',
      'preview 2',
    ])
  })

  it('shows the feature label when present and omits it otherwise', async () => {
    renderList(serve({ threads: [summary(1, { feature_label: 'exon 1 of gene X' }), summary(2)], bins: [] }))
    const buttons = await screen.findAllByRole('button')
    expect(buttons[0]?.querySelector('.in-view-label')?.textContent).toBe('exon 1 of gene X')
    expect(buttons[1]?.querySelector('.in-view-label')).toBeNull()
  })

  it('shows author and "1 comment" / "N comments"', async () => {
    renderList(serve({ threads: [summary(1), summary(2, { comment_count: 5 })], bins: [] }))
    const buttons = await screen.findAllByRole('button')
    expect(buttons[0]?.textContent).toContain('Author 1')
    expect(buttons[0]?.textContent).toMatch(/\b1 comment$/)
    expect(buttons[1]?.textContent).toMatch(/\b5 comments$/)
  })

  it('mutes the author of a deleted account only', async () => {
    renderList(
      serve({
        threads: [summary(1, { author: { display_name: 'gone', deleted: true } }), summary(2)],
        bins: [],
      }),
    )
    const authors = [...(await screen.findAllByRole('button'))].map((b) => b.querySelector('.comment-author'))
    expect(authors[0]?.className).toContain('muted')
    expect(authors[1]?.className).not.toContain('muted')
  })

  it('clicking a thread calls onOpen with its id', async () => {
    const user = userEvent.setup()
    const { onOpen } = renderList(serve({ threads: [summary(1), summary(2)], bins: [] }))
    await user.click((await screen.findAllByRole('button'))[1])
    expect(onOpen).toHaveBeenCalledTimes(1)
    expect(onOpen).toHaveBeenCalledWith(summary(2).id)
  })

  it('an error shows an alert with Retry, and Retry fetches again', async () => {
    const user = userEvent.setup()
    const getMarkers = vi
      .fn<CommentsApi['getMarkers']>()
      .mockRejectedValueOnce(new ApiFailure(503, 'server detail', 'unavailable'))
      .mockResolvedValueOnce({ threads: [summary(1)], bins: [] })
    renderList(getMarkers)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the comments in view.')
    expect(alert.textContent).not.toContain('server detail')
    await user.click(within(alert).getByRole('button', { name: 'Retry' }))
    expect(await screen.findByRole('list', { name: 'Comments in view' })).toBeTruthy()
    expect(getMarkers).toHaveBeenCalledTimes(2)
  })

  it('hostile preview, display name and label are literal text', async () => {
    const hostile = [
      '<img src=x onerror=alert(1)>',
      '<script>window.__y = 1</script>',
      'https://evil.example',
      '[a](javascript:alert(1))',
    ]
    renderList(
      serve({
        threads: hostile.map((h, i) =>
          summary(i + 1, { preview: h, feature_label: h, author: { display_name: h, deleted: false } }),
        ),
        bins: [],
      }),
    )
    const list = await screen.findByRole('list', { name: 'Comments in view' })
    expect(list.querySelectorAll('img, script, a, strong, em, code')).toHaveLength(0)
    const buttons = within(list).getAllByRole('button')
    hostile.forEach((h, i) => {
      expect(buttons[i]?.querySelector('.in-view-preview')?.textContent).toBe(h)
      expect(buttons[i]?.querySelector('.in-view-label')?.textContent).toBe(h)
      expect(buttons[i]?.querySelector('.comment-author')?.textContent).toBe(h)
      expect(buttons[i]?.querySelector('.in-view-preview')?.children).toHaveLength(0)
    })
    expect((window as unknown as { __y?: number }).__y).toBeUndefined()
  })

  describe('moving to another region', () => {
    const MOVED = { refName: 'NC_000001.1', start: 5000, end: 6000 }
    function deferred() {
      let resolve!: (m: Markers) => void
      let reject!: (e: unknown) => void
      const promise = new Promise<Markers>((res, rej) => {
        resolve = res
        reject = rej
      })
      return { promise, resolve, reject }
    }
    const route =
      (second: ReturnType<typeof deferred>): CommentsApi['getMarkers'] =>
      (_a, _s, start) =>
        start === 0 ? Promise.resolve({ threads: [summary(1), summary(2)], bins: [] }) : second.promise

    it('keeps the old list, busy, without a loading text; then shows the new one, not busy', async () => {
      const second = deferred()
      const { moveTo } = renderList(route(second))
      const list = await screen.findByRole('list', { name: 'Comments in view' })
      expect(list.getAttribute('aria-busy')).toBe('false')
      moveTo(MOVED)
      expect(screen.queryByText(/Loading comments in view/)).toBeNull()
      const busy = screen.getByRole('list', { name: 'Comments in view' })
      expect(busy.textContent).toContain('preview 1')
      expect(busy.getAttribute('aria-busy')).toBe('true')
      await act(async () => {
        second.resolve({ threads: [summary(3)], bins: [] })
        await second.promise
      })
      const done = screen.getByRole('list', { name: 'Comments in view' })
      expect(done.textContent).toContain('preview 3')
      expect(done.textContent).not.toContain('preview 1')
      expect(done.getAttribute('aria-busy')).toBe('false')
    })

    it('a focused item that is in both answers keeps focus', async () => {
      const second = deferred()
      const { moveTo } = renderList(route(second))
      const buttons = await screen.findAllByRole('button')
      act(() => {
        buttons[1]?.focus()
      })
      expect(document.activeElement).toBe(buttons[1])
      moveTo(MOVED)
      await act(async () => {
        second.resolve({ threads: [summary(3), summary(2)], bins: [] })
        await second.promise
      })
      const after = screen.getAllByRole('button')
      expect(after[1]?.textContent).toContain('preview 2')
      expect(document.activeElement).toBe(after[1])
    })

    it('an error on the second region shows the alert', async () => {
      const second = deferred()
      const { moveTo } = renderList(route(second))
      await screen.findByRole('list', { name: 'Comments in view' })
      moveTo(MOVED)
      await act(async () => {
        second.reject(new ApiFailure(500, 'x'))
        await second.promise.catch(() => undefined)
      })
      expect((await screen.findByRole('alert')).textContent).toContain('Could not load the comments in view.')
      expect(screen.queryByRole('list')).toBeNull()
    })
  })
})

describe('InViewList previews are plain text', () => {
  it('shows Markdown syntax literally', async () => {
    renderList(serve({ threads: [summary(1, { preview: '**bold** [l](https://e.org)' })], bins: [] }))
    const el = await screen.findByText('**bold** [l](https://e.org)')
    expect(el.querySelector('strong, a')).toBeNull()
    expect(document.querySelector('strong, em, a[href^="https"]')).toBeNull()
  })
})
