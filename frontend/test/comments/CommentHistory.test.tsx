// @vitest-environment jsdom
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { Comment, CommentRevision } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { expectInert } from '../support/inert'
import { comment, deferred, renderThread, thread } from '../support/threadHarness'

beforeEach(() => {
  sessionStorage.clear()
})
afterEach(() => {
  sessionStorage.clear()
})

const EDITED_AT = '2026-12-05T09:30:00Z'
const edited = (over: Partial<Comment> = {}) =>
  comment(2, { mine: true, body: 'third **text**', revision: 3, edited_at: EDITED_AT, ...over })
const versions = (): CommentRevision[] => [
  { revision: 1, body: 'first **bold**', created_at: '2026-12-02T10:00:00Z' },
  { revision: 2, body: 'second _italic_', created_at: '2026-12-03T10:00:00Z' },
  { revision: 3, body: 'third **text**', created_at: EDITED_AT },
]

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}
const toggle = () => screen.getByRole<HTMLButtonElement>('button', { name: /history/i })
const panel = () => document.querySelector<HTMLElement>('section[aria-label="Edit history"]')

describe('the toggle', () => {
  it('is absent for an unedited comment', async () => {
    await open({ getThread: () => Promise.resolve(thread([comment(1), comment(2, { mine: true })])) })
    expect(screen.queryByRole('button', { name: /history/i })).toBeNull()
  })

  it('shows for an edited comment of anyone, with the version count, collapsed, and loads nothing', async () => {
    const { listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([comment(1, { revision: 2, edited_at: EDITED_AT })])),
    })
    expect(toggle().textContent).toBe('Show history (2 versions)')
    expect(toggle().getAttribute('aria-expanded')).toBe('false')
    expect(panel()?.hidden).toBe(true)
    expect(listCommentRevisions).not.toHaveBeenCalled()
  })

  it('aria-controls points at the history section', async () => {
    await open({ getThread: () => Promise.resolve(thread([edited()])) })
    const id = toggle().getAttribute('aria-controls')
    expect(id).toBeTruthy()
    expect(document.getElementById(id as string)).toBe(panel())
  })

  it('counts the versions as the current revision', async () => {
    await open({ getThread: () => Promise.resolve(thread([edited()])) })
    expect(toggle().textContent).toBe('Show history (3 versions)')
  })
})

describe('expanding', () => {
  it('shows a loading status, then the versions oldest first with "(current)" on the last', async () => {
    const hold = deferred<CommentRevision[]>()
    const { user, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => hold.promise,
    })
    await user.click(toggle())
    expect(screen.getByText('Loading the history…').getAttribute('role')).toBe('status')
    expect(toggle().getAttribute('aria-expanded')).toBe('true')
    expect(toggle().textContent).toBe('Hide history')
    expect(panel()?.hidden).toBe(false)
    expect(listCommentRevisions).toHaveBeenCalledTimes(1)
    expect(listCommentRevisions.mock.calls[0]?.[0]).toBe(edited().id)
    hold.resolve(versions())
    await screen.findByRole('list')
    const items = within(screen.getByRole('list')).getAllByRole('listitem')
    expect(items).toHaveLength(3)
    expect(items[0]?.textContent).toContain('Version 1')
    expect(items[1]?.textContent).toContain('Version 2')
    expect(items[2]?.textContent).toContain('Version 3 (current)')
    expect(items[0]?.textContent).not.toContain('(current)')
    expect(items[1]?.textContent).not.toContain('(current)')
    expect(screen.queryByText('Loading the history…')).toBeNull()
    // Markdown bodies
    expect(items[0]?.querySelector('strong')?.textContent).toBe('bold')
    expect(items[1]?.querySelector('em')?.textContent).toBe('italic')
    expect(items[2]?.querySelector('strong')?.textContent).toBe('text')
    // times
    expect(items.map((i) => i.querySelector('time')?.getAttribute('datetime'))).toEqual(
      versions().map((v) => v.created_at),
    )
  })

  it('focus stays on the toggle through expanding and collapsing', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => Promise.resolve(versions()),
    })
    await user.click(toggle())
    await screen.findByRole('list')
    expect(document.activeElement).toBe(toggle())
    await user.click(toggle())
    expect(document.activeElement).toBe(toggle())
  })

  it('a single list in the thread per open history; collapsing hides it and the label returns', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => Promise.resolve(versions()),
    })
    await user.click(toggle())
    await screen.findByRole('list')
    await user.click(toggle())
    expect(screen.queryByRole('list')).toBeNull()
    expect(toggle().textContent).toBe('Show history (3 versions)')
    expect(toggle().getAttribute('aria-expanded')).toBe('false')
    expect(panel()?.hidden).toBe(true)
  })

  it('collapsing while loading aborts the request', async () => {
    const hold = deferred<CommentRevision[]>()
    const { user, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => hold.promise,
    })
    await user.click(toggle())
    const signal = listCommentRevisions.mock.calls[0]?.[1]
    expect(signal.aborted).toBe(false)
    await user.click(toggle())
    expect(signal.aborted).toBe(true)
    hold.resolve(versions())
    await Promise.resolve()
    expect(screen.queryByRole('list')).toBeNull()
  })

  it('expanding again fetches again', async () => {
    const { user, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => Promise.resolve(versions()),
    })
    await user.click(toggle())
    await screen.findByRole('list')
    await user.click(toggle())
    await user.click(toggle())
    await screen.findByRole('list')
    expect(listCommentRevisions).toHaveBeenCalledTimes(2)
  })

  it('unmounting aborts an in-flight request', async () => {
    const hold = deferred<CommentRevision[]>()
    const { user, listCommentRevisions, unmount } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => hold.promise,
    })
    await user.click(toggle())
    const signal = listCommentRevisions.mock.calls[0]?.[1]
    unmount()
    expect(signal.aborted).toBe(true)
  })

  it('each open comment keeps its own history', async () => {
    const a = comment(1, { revision: 2, edited_at: EDITED_AT })
    const b = comment(2, { revision: 2, edited_at: EDITED_AT })
    const { user, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([a, b])),
      listCommentRevisions: (id) =>
        Promise.resolve([
          { revision: 1, body: `old of ${id.slice(-1)}`, created_at: '2026-12-02T10:00:00Z' },
          { revision: 2, body: `new of ${id.slice(-1)}`, created_at: EDITED_AT },
        ]),
    })
    const buttons = screen.getAllByRole('button', { name: /history/i })
    await user.click(buttons[1])
    await screen.findByText('old of 2')
    expect(screen.queryByText('old of 1')).toBeNull()
    expect(listCommentRevisions).toHaveBeenCalledTimes(1)
  })
})

describe('after a further edit', () => {
  it('an open history refetches when the revision changes and stays open', async () => {
    let revs = versions().slice(0, 2)
    let current = edited({ revision: 2, body: 'second _italic_' })
    const { user, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([current])),
      listCommentRevisions: () => Promise.resolve(revs),
      editComment: () => {
        revs = versions()
        current = edited({ revision: 3, body: 'third **text**' })
        return Promise.resolve(current)
      },
    })
    await user.click(toggle())
    await waitFor(() => {
      expect(screen.getAllByRole('listitem')).toHaveLength(2)
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    fireEvent.change(screen.getByRole('textbox', { name: 'Edit comment' }), { target: { value: 'third **text**' } })
    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => {
      expect(screen.getAllByRole('listitem')).toHaveLength(3)
    })
    expect(listCommentRevisions).toHaveBeenCalledTimes(2)
    expect(toggle().textContent).toBe('Hide history')
    expect(screen.getByText(/Version 3 \(current\)/)).toBeTruthy()
    expect(screen.queryByText(/Version 2 \(current\)/)).toBeNull()
  })

  describe('while the refetch is under way', () => {
    async function openThenEdit(second: Promise<CommentRevision[]> | (() => Promise<CommentRevision[]>)) {
      let calls = 0
      let current = edited({ revision: 2, body: 'second _italic_' })
      const ctx = await open({
        getThread: () => Promise.resolve(thread([current])),
        listCommentRevisions: () => {
          calls += 1
          if (calls === 1) return Promise.resolve(versions().slice(0, 2))
          return typeof second === 'function' ? second() : second
        },
        editComment: () => {
          current = edited({ revision: 3, body: 'third **text**' })
          return Promise.resolve(current)
        },
      })
      await ctx.user.click(toggle())
      await waitFor(() => {
        expect(screen.getAllByRole('listitem')).toHaveLength(2)
      })
      await ctx.user.click(screen.getByRole('button', { name: 'Edit' }))
      fireEvent.change(screen.getByRole('textbox', { name: 'Edit comment' }), { target: { value: 'third **text**' } })
      await ctx.user.click(screen.getByRole('button', { name: 'Save' }))
      return ctx
    }

    it('keeps the previous versions visible with aria-busy, and no loading text; then shows the new list', async () => {
      const hold = deferred<CommentRevision[]>()
      await openThenEdit(hold.promise)
      await waitFor(() => {
        expect(screen.getByRole('list').getAttribute('aria-busy')).toBe('true')
      })
      expect(screen.getAllByRole('listitem')).toHaveLength(2)
      expect(screen.queryByText('Loading the history…')).toBeNull()
      hold.resolve(versions())
      await waitFor(() => {
        expect(screen.getAllByRole('listitem')).toHaveLength(3)
      })
      expect(screen.getByRole('list').getAttribute('aria-busy')).toBe('false')
    })

    it('an error replaces the list', async () => {
      await openThenEdit(() => Promise.reject(new ApiFailure(500, 'down')))
      expect((await screen.findByRole('alert', { name: '' })).textContent).toContain('Could not load the history.')
      expect(screen.queryByRole('list')).toBeNull()
    })
  })

  it('the loading text shows only on the first load', async () => {
    const hold = deferred<CommentRevision[]>()
    const { user } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => hold.promise,
    })
    await user.click(toggle())
    expect(screen.getByText('Loading the history…')).toBeTruthy()
    expect(screen.queryByRole('list')).toBeNull()
    hold.resolve(versions())
    await screen.findByRole('list')
    expect(screen.queryByText('Loading the history…')).toBeNull()
  })

  it('a first edit makes the toggle appear', async () => {
    let current = comment(2, { mine: true, body: 'one' })
    const { user } = await open({
      getThread: () => Promise.resolve(thread([current])),
      editComment: () => {
        current = comment(2, { mine: true, body: 'two', revision: 2, edited_at: EDITED_AT })
        return Promise.resolve(current)
      },
    })
    expect(screen.queryByRole('button', { name: /history/i })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    fireEvent.change(screen.getByRole('textbox', { name: 'Edit comment' }), { target: { value: 'two' } })
    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => {
      expect(toggle().textContent).toBe('Show history (2 versions)')
    })
  })
})

describe('failures', () => {
  it.each([404, 410])('%i: says the comment was removed and refetches the thread', async (status) => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => Promise.reject(new ApiFailure(status, 'gone')),
    })
    await user.click(toggle())
    expect((await screen.findByText('This comment has been removed.')).getAttribute('role')).toBe('status')
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull()
  })

  it.each([0, 500, 429])('%i: "Could not load the history." with Retry, which fetches again', async (status) => {
    let calls = 0
    const { user, getThread, listCommentRevisions } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => {
        calls += 1
        return calls === 1 ? Promise.reject(new ApiFailure(status, 'nope')) : Promise.resolve(versions())
      },
    })
    await user.click(toggle())
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the history.')
    expect(getThread).toHaveBeenCalledTimes(1)
    await user.click(within(alert).getByRole('button', { name: 'Retry' }))
    await screen.findByRole('list')
    expect(listCommentRevisions).toHaveBeenCalledTimes(2)
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('a non-ApiFailure error is the retryable message', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([edited()])),
      listCommentRevisions: () => Promise.reject(new Error('boom')),
    })
    await user.click(toggle())
    expect((await screen.findByRole('alert')).textContent).toContain('Could not load the history.')
  })
})

describe('hostile history', () => {
  const HOSTILE = [
    '<img src=x onerror="window.__xss=1"> first',
    '<script>window.__xss=2</script> [js](javascript:window.__xss=3) [JS](JaVaScRiPt:alert(4))',
    '[data](data:text/html;base64,PHNjcmlwdD4=) <javascript:alert(7)> ![pixel](https://evil.example/p.png)',
    '<a href="javascript:alert(9)" onclick="alert(10)">raw</a> <iframe src="https://evil.example"></iframe> **ok** [ok](https://example.org/ok)',
  ]

  it('every revision stays inert and its markup is shown as text', async () => {
    const revs: CommentRevision[] = HOSTILE.map((body, i) => ({
      revision: i + 1,
      body,
      created_at: `2026-12-0${String(i + 1)}T10:00:00Z`,
    }))
    const { user } = await open({
      getThread: () => Promise.resolve(thread([edited({ revision: 4, body: HOSTILE[3] ?? '' })])),
      listCommentRevisions: () => Promise.resolve(revs),
    })
    await user.click(toggle())
    const list = await screen.findByRole('list')
    expect(within(list).getAllByRole('listitem')).toHaveLength(4)
    expectInert(list)
    expect(list.textContent).toContain('<img src=x onerror="window.__xss=1">')
    expect(list.textContent).toContain('<script>window.__xss=2</script>')
    expect(list.textContent).toContain('<a href="javascript:alert(9)" onclick="alert(10)">')
    // the allowed link survives, with a safe rel
    const ok = list.querySelector('a')
    expect(ok?.getAttribute('href')).toBe('https://example.org/ok')
    expect(ok?.getAttribute('rel')).toBe('nofollow noopener noreferrer ugc')
    expect((window as unknown as { __xss?: unknown }).__xss).toBeUndefined()
  })

  it('the edited comment body in the thread is inert too', async () => {
    await open({
      getThread: () => Promise.resolve(thread([edited({ body: HOSTILE.join('\n\n') })])),
    })
    expectInert(document.querySelector('.comment-body') as Element)
  })
})
