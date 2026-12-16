// @vitest-environment jsdom
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useEffect } from 'react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { SessionProvider, useSession, type SessionControl } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Comment, CommentsApi, Thread } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { CommentsPanel } from '../../src/comments/CommentsPanel'
import { formatTime } from '../../src/comments/formatTime'
import { fakeAccounts, fakeComments } from '../support/fakeApi'
import { TestCommentsProvider } from '../support/commentsProvider'

const T1 = '11111111-1111-4111-8111-111111111111'
const T2 = '22222222-2222-4222-8222-222222222222'
const ASSEMBLY = 'GCF_000000001.1'

function comment(n: number, over: Partial<Comment> = {}): Comment {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    status: 'visible',
    body: `body ${String(n)}`,
    author: { display_name: `Author ${String(n)}`, deleted: false },
    revision: 1,
    created_at: `2026-12-0${String(n)}T10:00:00Z`,
    mine: false,
    ...over,
  }
}

function thread(id: string, comments: Comment[], over: Partial<Thread> = {}): Thread {
  return {
    id,
    assembly: ASSEMBLY,
    sequence: 'NC_000001.1',
    start: 1200,
    end: 1400,
    comment_count: comments.filter((c) => c.status === 'visible').length,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-02T10:00:00Z',
    comments,
    ...over,
  }
}

interface Props {
  threadId?: string | undefined
  accession?: string
  focusHeading?: boolean
  markers?: CommentsApi['getMarkers']
}

/** The session control of the rendered tree, so a test can sign in or out. */
let session: SessionControl | undefined
const keepSession = (s: SessionControl) => {
  session = s
}
function SessionProbe() {
  const s = useSession()
  useEffect(() => {
    keepSession(s)
  }, [s])
  return null
}

function renderPanel(getThread: CommentsApi['getThread'], props: Props = {}) {
  const onClose = vi.fn()
  const onShow = vi.fn()
  const onFocused = vi.fn()
  const onOpenThread = vi.fn()
  const api: Api = {
    comments: fakeComments({ getThread, ...(props.markers && { getMarkers: props.markers }) }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const ui = (p: Props) => (
    <ApiProvider api={api}>
      <SessionProvider>
        <SessionProbe />
        <MemoryRouter>
          <TestCommentsProvider accession={p.accession ?? ASSEMBLY}>
            <CommentsPanel
              threadId={'threadId' in p ? p.threadId : T1}
              accession={p.accession ?? ASSEMBLY}
              sequences={[{ name: 'NC_000001.1', length: 5000, aliases: ['1'] }]}
              region={{ refName: 'NC_000001.1', start: 0, end: 5000 }}
              onOpenThread={onOpenThread}
              focusHeading={p.focusHeading ?? false}
              onFocused={onFocused}
              onClose={onClose}
              onShow={onShow}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>
  )
  const utils = render(ui(props))
  return {
    ...utils,
    onClose,
    onShow,
    onFocused,
    onOpenThread,
    rerenderWith: (p: Props) => {
      utils.rerender(ui(p))
    },
  }
}

const bodies = () => [...document.querySelectorAll('.comment-body')].map((e) => e.textContent)

describe('the panel without a thread', () => {
  const markers: CommentsApi['getMarkers'] = () =>
    Promise.resolve({
      threads: [
        {
          id: T2,
          sequence: 'NC_000001.1',
          start: 10,
          end: 20,
          comment_count: 2,
          created_at: '2026-12-01T10:00:00Z',
          last_activity_at: '2026-12-01T10:00:00Z',
          preview: 'listed preview',
          author: { display_name: 'Lister', deleted: false },
        },
      ],
      bins: [],
    })

  it('is a labelled Comments region showing the comments in view', async () => {
    renderPanel(() => Promise.reject(new Error('unused')), { threadId: undefined, markers })
    const region = screen.getByRole('complementary', { name: 'Comments' })
    expect(await within(region).findByRole('list', { name: 'Comments in view' })).toBeTruthy()
    expect(region.textContent).toContain('listed preview')
    expect(region.textContent).not.toContain('Select a comment marker')
  })

  it('opening a comment from the list calls onOpenThread with its id', async () => {
    const user = userEvent.setup()
    const { onOpenThread } = renderPanel(() => Promise.reject(new Error('unused')), { threadId: undefined, markers })
    await user.click(await screen.findByRole('button', { name: /listed preview/ }))
    expect(onOpenThread).toHaveBeenCalledWith(T2)
  })

  it('an open thread replaces the list', async () => {
    renderPanel(() => Promise.resolve(thread(T1, [comment(1)])), { markers })
    await screen.findByRole('heading', { level: 4 })
    expect(screen.queryByRole('list', { name: 'Comments in view' })).toBeNull()
  })

  it('Escape does nothing (nothing to close)', async () => {
    const user = userEvent.setup()
    const { onClose } = renderPanel(() => Promise.reject(new Error('unused')), { threadId: undefined })
    await user.click(screen.getByRole('complementary', { name: 'Comments' }))
    await user.keyboard('{Escape}')
    expect(onClose).not.toHaveBeenCalled()
  })
})

describe('a loaded thread', () => {
  const read =
    (cs: Comment[], over: Partial<Thread> = {}) =>
    () =>
      Promise.resolve(thread(T1, cs, over))

  it('shows a loading status first, then the thread', async () => {
    renderPanel(read([comment(1)]))
    expect(screen.getByRole('status').textContent).toBe('Loading the thread…')
    await screen.findByRole('heading', { level: 4 })
    expect(screen.queryByText(/Loading the thread/)).toBeNull()
  })

  it('requests the thread by id with an AbortSignal', async () => {
    const getThread = vi.fn<CommentsApi['getThread']>(() => Promise.resolve(thread(T1, [comment(1)])))
    renderPanel(getThread)
    await screen.findByRole('heading', { level: 4 })
    expect(getThread).toHaveBeenCalledTimes(1)
    expect(getThread.mock.calls[0]?.[0]).toBe(T1)
    expect(getThread.mock.calls[0]?.[1]).toBeInstanceOf(AbortSignal)
  })

  it('comments appear in the order the server sent them (oldest first)', async () => {
    renderPanel(read([comment(1), comment(2), comment(3)]))
    await screen.findByRole('heading', { level: 4 })
    expect(bodies()).toEqual(['body 1', 'body 2', 'body 3'])
  })

  it('the heading is the feature label when there is one, else "Comment on <location>"', async () => {
    const { unmount } = renderPanel(
      read([comment(1)], {
        feature_context: {
          annotation_set_id: 'set',
          feature_id: 'f',
          part: 'exon',
          label: 'exon 1 of transcript XM_900001.1 (gene orxA)',
        },
      }),
    )
    expect((await screen.findByRole('heading', { level: 4 })).textContent).toBe(
      'exon 1 of transcript XM_900001.1 (gene orxA)',
    )
    unmount()
    renderPanel(read([comment(1)]))
    expect((await screen.findByRole('heading', { level: 4 })).textContent).toBe('Comment on NC_000001.1:1,201..1,400')
  })

  it('shows the 1-based location line, a Permalink to /t/{id}, Show in view and Close', async () => {
    renderPanel(read([comment(1)]))
    await screen.findByRole('heading', { level: 4 })
    expect(screen.getAllByText('NC_000001.1:1,201..1,400').length).toBeGreaterThanOrEqual(1)
    expect(screen.getByRole('link', { name: 'Permalink' }).getAttribute('href')).toBe(`/t/${T1}`)
    expect(screen.getByRole('button', { name: 'Show in view' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Close' })).toBeTruthy()
  })

  it('Show in view passes the padded span to onShow', async () => {
    const user = userEvent.setup()
    const { onShow } = renderPanel(read([comment(1)]))
    await user.click(await screen.findByRole('button', { name: 'Show in view' }))
    expect(onShow).toHaveBeenCalledWith({ refName: 'NC_000001.1', start: 800, end: 1800 })
  })

  it('Close calls onClose, and Escape inside the panel does too', async () => {
    const user = userEvent.setup()
    const { onClose } = renderPanel(read([comment(1)]))
    await user.click(await screen.findByRole('button', { name: 'Close' }))
    expect(onClose).toHaveBeenCalledTimes(1)
    screen.getByRole('button', { name: 'Show in view' }).focus()
    await user.keyboard('{Escape}')
    expect(onClose).toHaveBeenCalledTimes(2)
  })

  it('shows the author, a <time> with the ISO value, and the author of a deleted account as "deleted user"', async () => {
    renderPanel(
      read([
        comment(1),
        comment(2, { author: { display_name: 'whatever', deleted: true } }),
        comment(3, { author: undefined }),
      ]),
    )
    await screen.findByRole('heading', { level: 4 })
    const articles = screen.getAllByRole('article')
    expect(within(articles[0]).getByText('Author 1')).toBeTruthy()
    const time = articles[0]?.querySelector('time')
    expect(time?.getAttribute('datetime')).toBe('2026-12-01T10:00:00Z')
    expect(time?.textContent).toBe(formatTime('2026-12-01T10:00:00Z'))
    expect(articles[1]?.querySelector('.comment-author')?.textContent).toBe('whatever')
    expect(articles[1]?.querySelector('.comment-author')?.className).toContain('muted')
    expect(articles[2]?.querySelector('.comment-author')?.textContent).toBe('deleted user')
  })

  it('placeholders show [deleted] and [removed by a moderator] with no author and no body', async () => {
    renderPanel(
      read([
        comment(1, { status: 'deleted', body: undefined, author: undefined }),
        comment(2, { status: 'hidden', body: undefined, author: undefined }),
        comment(3),
      ]),
    )
    await screen.findByRole('heading', { level: 4 })
    const articles = screen.getAllByRole('article')
    expect(articles[0]?.textContent).toBe('[deleted]')
    expect(articles[1]?.textContent).toBe('[removed by a moderator]')
    expect(articles[0]?.querySelector('time')).toBeNull()
    expect(articles[0]?.querySelector('.comment-body')).toBeNull()
    expect(bodies()).toEqual(['body 3'])
  })

  it('a hostile body never becomes live HTML: raw tags stay text, no unsafe anchors', async () => {
    const hostile =
      '**bold** <script>window.__x = 1</script><img src=x onerror="window.__x = 2"> [click](javascript:alert(1)) ' +
      '<a href="https://evil.example">evil</a>'
    renderPanel(read([comment(1, { body: hostile })]))
    await screen.findByRole('heading', { level: 4 })
    const body = document.querySelector('.comment-body') as HTMLElement
    expect(body.textContent).toContain('<script>window.__x = 1</script>')
    expect(body.textContent).toContain('<img src=x onerror="window.__x = 2">')
    expect(body.textContent).toContain('<a href="https://evil.example">evil</a>')
    expect(body.querySelector('script, img, iframe, style, svg')).toBeNull()
    expect(document.querySelectorAll('article a')).toHaveLength(0)
    expect(body.querySelector('strong')?.textContent).toBe('bold')
    expect((window as unknown as { __x?: number }).__x).toBeUndefined()
  })

  it('keeps line breaks in the text as <br> and paragraphs', async () => {
    renderPanel(read([comment(1, { body: 'line one\n\nline three\nline four' })]))
    await screen.findByRole('heading', { level: 4 })
    const ps = document.querySelectorAll('.comment-body p')
    expect(ps).toHaveLength(2)
    expect(ps[0].textContent).toBe('line one')
    expect(ps[1].querySelectorAll('br')).toHaveLength(1)
    expect(ps[1].textContent).toBe('line three\nline four')
  })

  it('a hostile display name is text too', async () => {
    renderPanel(read([comment(1, { author: { display_name: '<img src=x onerror=alert(1)>', deleted: false } })]))
    await screen.findByRole('heading', { level: 4 })
    expect(document.querySelector('.comment-author')?.textContent).toBe('<img src=x onerror=alert(1)>')
    expect(document.querySelector('.comment img')).toBeNull()
  })

  it('a hostile feature label in the heading is text', async () => {
    renderPanel(
      read([comment(1)], {
        feature_context: { annotation_set_id: 's', feature_id: 'f', part: 'gene', label: '<b>gene</b> <img src=x>' },
      }),
    )
    const heading = await screen.findByRole('heading', { level: 4 })
    expect(heading.textContent).toBe('<b>gene</b> <img src=x>')
    expect(heading.children).toHaveLength(0)
  })
})

describe('errors', () => {
  const failing = (status: number, code?: string) => () => Promise.reject(new ApiFailure(status, 'server detail', code))

  it('404: "This thread does not exist." with Close', async () => {
    const user = userEvent.setup()
    const { onClose } = renderPanel(failing(404, 'not_found'))
    expect((await screen.findByText('This thread does not exist.')).getAttribute('role')).toBe('status')
    expect(document.body.textContent).not.toContain('server detail')
    await user.click(screen.getByRole('button', { name: 'Close' }))
    expect(onClose).toHaveBeenCalled()
  })

  it('410: "This thread has been removed." with Close', async () => {
    renderPanel(failing(410, 'gone'))
    expect((await screen.findByText('This thread has been removed.')).getAttribute('role')).toBe('status')
    expect(screen.getByRole('button', { name: 'Close' })).toBeTruthy()
  })

  it.each([0, 500, 503, 429])('status %i: "Could not load the thread." with Retry and Close', async (status) => {
    renderPanel(failing(status))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the thread.')
    expect(alert.textContent).not.toContain('server detail')
    expect(within(alert).getByRole('button', { name: 'Retry' })).toBeTruthy()
    expect(within(alert).getByRole('button', { name: 'Close' })).toBeTruthy()
  })

  it('a non-ApiFailure error is the same generic message', async () => {
    renderPanel(() => Promise.reject(new Error('boom')))
    expect((await screen.findByRole('alert')).textContent).toContain('Could not load the thread.')
  })

  it('Retry loads again and shows the thread', async () => {
    const user = userEvent.setup()
    const getThread = vi
      .fn<CommentsApi['getThread']>()
      .mockRejectedValueOnce(new ApiFailure(503, 'x', 'unavailable'))
      .mockResolvedValueOnce(thread(T1, [comment(1)]))
    renderPanel(getThread)
    await user.click(await screen.findByRole('button', { name: 'Retry' }))
    await screen.findByRole('heading', { level: 4 })
    expect(getThread).toHaveBeenCalledTimes(2)
    expect(bodies()).toEqual(['body 1'])
  })

  it('a malformed id is a 404 message and makes no request', async () => {
    const getThread = vi.fn<CommentsApi['getThread']>()
    renderPanel(getThread, { threadId: '../../etc/passwd' })
    expect(await screen.findByText('This thread does not exist.')).toBeTruthy()
    expect(getThread).not.toHaveBeenCalled()
  })

  it.each(['', 'x', '<script>', 'thread:1', `${T1}/comments`])('the malformed id %j makes no request', async (id) => {
    const getThread = vi.fn<CommentsApi['getThread']>()
    renderPanel(getThread, { threadId: id })
    expect(await screen.findByText('This thread does not exist.')).toBeTruthy()
    expect(getThread).not.toHaveBeenCalled()
  })
})

describe('a thread on another genome', () => {
  it('says so and links to the permalink, with Close; no comments are shown', async () => {
    renderPanel(() => Promise.resolve(thread(T1, [comment(1)], { assembly: 'GCF_000000002.1' })), {
      accession: ASSEMBLY,
    })
    expect(await screen.findByText('This thread is on another genome.')).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Open it there' }).getAttribute('href')).toBe(`/t/${T1}`)
    expect(screen.getByRole('button', { name: 'Close' })).toBeTruthy()
    expect(bodies()).toEqual([])
    expect(screen.queryByRole('button', { name: 'Show in view' })).toBeNull()
  })
})

describe('focus', () => {
  const read = () => Promise.resolve(thread(T1, [comment(1)]))

  it('moves to the heading once loaded when focusHeading is set, and reports it', async () => {
    const { onFocused } = renderPanel(read, { focusHeading: true })
    const heading = await screen.findByRole('heading', { level: 4 })
    await waitFor(() => {
      expect(document.activeElement).toBe(heading)
    })
    expect(heading.tabIndex).toBe(-1)
    expect(onFocused).toHaveBeenCalledTimes(1)
  })

  it('does not move focus while still loading', async () => {
    const { onFocused } = renderPanel(() => new Promise<Thread>(() => undefined), { focusHeading: true })
    await act(async () => {
      await Promise.resolve()
    })
    expect(onFocused).not.toHaveBeenCalled()
  })

  it('does not move focus when opened from the URL (focusHeading false)', async () => {
    const outside = document.createElement('button')
    document.body.append(outside)
    outside.focus()
    const { onFocused } = renderPanel(read, { focusHeading: false })
    await screen.findByRole('heading', { level: 4 })
    expect(document.activeElement).toBe(outside)
    expect(onFocused).not.toHaveBeenCalled()
    outside.remove()
  })

  it('does not take focus when the thread fails to load', async () => {
    const { onFocused } = renderPanel(() => Promise.reject(new ApiFailure(404, 'x')), { focusHeading: true })
    await screen.findByText('This thread does not exist.')
    expect(onFocused).not.toHaveBeenCalled()
  })
})

describe('switching threads and unmounting', () => {
  function deferred() {
    let resolve!: (t: Thread) => void
    const promise = new Promise<Thread>((r) => {
      resolve = r
    })
    return { promise, resolve }
  }

  it('aborts the request of the old thread when another is opened; its late answer never shows', async () => {
    const first = deferred()
    const second = deferred()
    const signals: AbortSignal[] = []
    const getThread = vi.fn((id: string, signal: AbortSignal) => {
      signals.push(signal)
      return id === T1 ? first.promise : second.promise
    })
    const { rerenderWith } = renderPanel(getThread)
    rerenderWith({ threadId: T2 })
    expect(signals[0]?.aborted).toBe(true)
    expect(signals[1]?.aborted).toBe(false)
    await act(async () => {
      first.resolve(thread(T1, [comment(1, { body: 'OLD THREAD' })]))
      await first.promise
    })
    expect(screen.queryByText('OLD THREAD')).toBeNull()
    await act(async () => {
      second.resolve(thread(T2, [comment(2, { body: 'NEW THREAD' })]))
      await second.promise
    })
    expect(await screen.findByText('NEW THREAD')).toBeTruthy()
    expect(screen.queryByText('OLD THREAD')).toBeNull()
  })

  it('a late answer for the old thread does not replace a newer one that arrived first', async () => {
    const first = deferred()
    const second = deferred()
    const { rerenderWith } = renderPanel((id) => (id === T1 ? first.promise : second.promise))
    rerenderWith({ threadId: T2 })
    await act(async () => {
      second.resolve(thread(T2, [comment(2, { body: 'NEW THREAD' })]))
      await second.promise
    })
    await act(async () => {
      first.resolve(thread(T1, [comment(1, { body: 'OLD THREAD' })]))
      await first.promise
    })
    expect(bodies()).toEqual(['NEW THREAD'])
  })

  it('closing (threadId undefined) aborts the request and shows the list again', async () => {
    let signal: AbortSignal | undefined
    const { rerenderWith } = renderPanel((_id, s) => {
      signal = s
      return new Promise<Thread>(() => undefined)
    })
    rerenderWith({ threadId: undefined })
    expect(signal?.aborted).toBe(true)
    expect(await screen.findByText('No comments in view.')).toBeTruthy()
  })

  it('aborts on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = renderPanel((_id, s) => {
      signal = s
      return new Promise<Thread>(() => undefined)
    })
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })

  it('opening the same thread id again does not refetch', async () => {
    const getThread = vi.fn(() => Promise.resolve(thread(T1, [comment(1)])))
    const { rerenderWith } = renderPanel(getThread)
    await screen.findByRole('heading', { level: 4 })
    rerenderWith({ threadId: T1 })
    expect(getThread).toHaveBeenCalledTimes(1)
  })
})

describe('formatTime', () => {
  it('formats a valid timestamp in the reader locale and returns an invalid one unchanged', () => {
    expect(formatTime('2026-12-06T10:00:00Z')).not.toBe('2026-12-06T10:00:00Z')
    expect(formatTime('2026-12-06T10:00:00Z')).toContain('2026')
    expect(formatTime('not a date')).toBe('not a date')
    expect(formatTime('')).toBe('')
  })
})

describe('the session', () => {
  it('loads the thread again when the viewer signs in or out', async () => {
    const getThread = vi.fn<CommentsApi['getThread']>(() => Promise.resolve(thread(T1, [comment(1)])))
    renderPanel(getThread)
    await screen.findByRole('heading', { level: 4 })
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(1)
    })
    act(() => {
      session?.signedIn({ email: 'a@example.org', display_name: 'A', created_at: '2026-12-01T10:00:00Z' })
    })
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    await screen.findByRole('heading', { level: 4 })
    act(() => {
      session?.signedOut()
    })
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(3)
    })
    expect(await screen.findByRole('heading', { level: 4 })).toBeTruthy()
  })
})
