// @vitest-environment jsdom
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Comment } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { EDIT_CONFLICT } from '../../src/comments/messages'
import { expectInert } from '../support/inert'
import { ACC, comment, deferred, HERE, renderThread, T1, thread } from '../support/threadHarness'

const fail = (status: number, message = 'server says no') => new ApiFailure(status, message)
const GENERIC = 'Something went wrong. Try again.'
const UNREACHABLE = 'Could not reach the server. Check your connection and try again.'
const EDIT_KEY = 'gb.edit-draft'
const REPLY_KEY = 'gb.reply-draft'

beforeEach(() => {
  sessionStorage.clear()
})
afterEach(() => {
  sessionStorage.clear()
})

const others = comment(1)
const mine = (over: Partial<Comment> = {}) => comment(2, { mine: true, body: 'my words', ...over })
const mine2 = () => comment(3, { mine: true, body: 'my other words' })
const placeholder = (status: 'deleted' | 'hidden') =>
  comment(2, { status, body: undefined, author: undefined, revision: undefined })

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}
const editButtons = () => screen.queryAllByRole('button', { name: 'Edit' })
const box = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Edit comment' })
const save = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Save' })
const type = (text: string) => {
  fireEvent.change(box(), { target: { value: text } })
}
const bodies = () => [...document.querySelectorAll('.comment-body')].map((e) => e.textContent)
const stored = (key: string) => JSON.parse(sessionStorage.getItem(key) ?? 'null') as unknown

describe('which comments offer Edit', () => {
  it('only visible comments that are mine and carry a revision', async () => {
    await open({
      getThread: () =>
        Promise.resolve(
          thread([
            comment(1),
            comment(2, { mine: true }),
            comment(3, { status: 'deleted', body: undefined, author: undefined, revision: undefined, mine: false }),
            comment(4, { status: 'hidden', body: undefined, author: undefined, revision: undefined, mine: false }),
            comment(5, { mine: true }),
            comment(6, { mine: true, revision: undefined }),
          ]),
        ),
    })
    const articles = [...document.querySelectorAll('article')]
    expect(articles).toHaveLength(6)
    expect(articles.map((a) => within(a).queryByRole('button', { name: 'Edit' }) !== null)).toEqual([
      false,
      true,
      false,
      false,
      true,
      false,
    ])
  })

  it('a placeholder never shows Edit or history, even when it claims to be mine and edited', async () => {
    const claims = { mine: true, revision: 3, edited_at: '2026-12-03T10:00:00Z' }
    const { listCommentRevisions } = await open({
      getThread: () =>
        Promise.resolve(
          thread([
            others,
            comment(3, { status: 'deleted', body: undefined, author: undefined, ...claims }),
            comment(4, { status: 'hidden', body: undefined, author: undefined, ...claims }),
          ]),
        ),
    })
    expect(editButtons()).toHaveLength(0)
    expect(screen.queryByRole('button', { name: /history/i })).toBeNull()
    expect(screen.queryByText(/edited/)).toBeNull()
    expect(listCommentRevisions).not.toHaveBeenCalled()
  })

  it('signed out: nobody sees Edit', async () => {
    renderThread({ getThread: () => Promise.resolve(thread([others])), getSession: () => Promise.resolve(undefined) })
    await screen.findByText('body 1')
    expect(editButtons()).toHaveLength(0)
  })
})

describe('opening the editor', () => {
  it('shows a labelled textarea prefilled with the raw text, focused, caret at the end', async () => {
    const raw = 'Original **bold**\nsecond line'
    const { user } = await open({ getThread: () => Promise.resolve(thread([others, mine({ body: raw })])) })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    expect(box().value).toBe(raw)
    expect(document.activeElement).toBe(box())
    expect(box().selectionStart).toBe(raw.length)
    expect(box().selectionEnd).toBe(raw.length)
    expect(screen.getByRole('button', { name: 'Save' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeTruthy()
    // the rendered body is replaced by the form
    expect(bodies()).toEqual(['body 1'])
  })

  it('is one editor per thread: no other Edit, and the edited comment has no Delete', async () => {
    const { user } = await open({ getThread: () => Promise.resolve(thread([others, mine(), mine2()])) })
    expect(editButtons()).toHaveLength(2)
    await user.click(editButtons()[0])
    expect(screen.getAllByRole('textbox', { name: 'Edit comment' })).toHaveLength(1)
    expect(editButtons()).toHaveLength(0)
    // only the other own comment still offers Delete
    expect(screen.getAllByRole('button', { name: 'Delete' })).toHaveLength(1)
    const articles = [...document.querySelectorAll('article')]
    expect(within(articles[1]).queryByRole('button', { name: 'Delete' })).toBeNull()
    expect(within(articles[2]).getByRole('button', { name: 'Delete' })).toBeTruthy()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(editButtons()).toHaveLength(2)
    expect(screen.getAllByRole('button', { name: 'Delete' })).toHaveLength(2)
  })

  it('Cancel closes without a request, discards the text and returns focus to Edit', async () => {
    const { user, editComment } = await open({ getThread: () => Promise.resolve(thread([mine()])) })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('something else')
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    expect(bodies()).toEqual(['my words'])
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Edit' }))
    })
    expect(editComment).not.toHaveBeenCalled()
    // reopening starts again from the saved text
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    expect(box().value).toBe('my words')
  })

  it('Escape closes like Cancel and does not reach outer handlers', async () => {
    const outer = vi.fn()
    document.addEventListener('keydown', outer)
    try {
      const { user, editComment } = await open({ getThread: () => Promise.resolve(thread([mine()])) })
      await user.click(screen.getByRole('button', { name: 'Edit' }))
      outer.mockClear()
      await user.keyboard('{Escape}')
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
      await waitFor(() => {
        expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Edit' }))
      })
      expect(editComment).not.toHaveBeenCalled()
      expect(outer).not.toHaveBeenCalled()
    } finally {
      document.removeEventListener('keydown', outer)
    }
  })

  it('Escape while saving does nothing', async () => {
    const hold = deferred<Comment>()
    const { user } = await open({
      getThread: () => Promise.resolve(thread([mine()])),
      editComment: () => hold.promise,
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('changed')
    await user.click(save())
    fireEvent.keyDown(box().closest('form') as HTMLFormElement, { key: 'Escape' })
    expect(screen.getByRole('textbox', { name: 'Edit comment' })).toBeTruthy()
    hold.resolve(mine({ body: 'changed' }))
  })
})

describe('body rules', () => {
  it.each([
    ['empty', '', 'Write a comment.'],
    ['blank', '  \n\t ', 'Write a comment.'],
    ['control characters', 'a\u0007b', 'Do not use control characters.'],
    ['too long', 'x'.repeat(10_001), 'Use at most 10,000 characters.'],
  ])('%s: shows the field error, sends nothing and keeps the editor', async (_n, text, message) => {
    const { user, editComment } = await open({ getThread: () => Promise.resolve(thread([mine()])) })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type(text)
    await user.click(save())
    expect(screen.getByText(message)).toBeTruthy()
    expect(box().getAttribute('aria-invalid')).toBe('true')
    expect(document.activeElement).toBe(box())
    expect(editComment).not.toHaveBeenCalled()
    type('fine')
    expect(screen.queryByText(message)).toBeNull()
  })

  it('exactly 10,000 characters is accepted', async () => {
    const { user, editComment } = await open({
      getThread: () => Promise.resolve(thread([mine()])),
      editComment: () => Promise.resolve(mine()),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('x'.repeat(10_000))
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(1)
    })
  })
})

describe('saving', () => {
  it('unchanged text sends nothing, closes and returns focus to Edit', async () => {
    const { user, editComment, getThread } = await open({ getThread: () => Promise.resolve(thread([mine()])) })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    await user.click(save())
    expect(editComment).not.toHaveBeenCalled()
    expect(getThread).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Edit' }))
    })
  })

  it('whitespace-only changes are real changes and are sent', async () => {
    const { user, editComment } = await open({
      getThread: () => Promise.resolve(thread([mine()])),
      editComment: () => Promise.resolve(mine()),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('my words ')
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledWith(mine().id, 'my words ', 1)
    })
  })

  it('a 200 sends id, text and the opening revision, refetches, shows the new text and "edited", focuses Edit', async () => {
    let current = mine({ revision: 3 })
    const { user, editComment, getThread } = await open({
      getThread: () => Promise.resolve(thread([others, current])),
      editComment: () => {
        current = mine({ revision: 4, body: 'new **text**', edited_at: '2026-12-09T12:00:00Z' })
        return Promise.resolve(current)
      },
    })
    expect(screen.queryByText(/edited/)).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('new **text**')
    await user.click(save())
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
    expect(editComment).toHaveBeenCalledTimes(1)
    expect(editComment).toHaveBeenCalledWith(current.id, 'new **text**', 3)
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(document.querySelectorAll('.comment-body strong')).toHaveLength(1)
    })
    const edited = document.querySelector('.comment-edited')
    expect(edited?.textContent).toContain('edited')
    expect(edited?.querySelector('time')?.getAttribute('datetime')).toBe('2026-12-09T12:00:00Z')
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Edit' }))
    })
  })

  it('an unedited comment shows no "edited"', async () => {
    await open({ getThread: () => Promise.resolve(thread([mine()])) })
    expect(document.querySelector('.comment-edited')).toBeNull()
  })

  it('disables the form while saving and ignores a second submit', async () => {
    const hold = deferred<Comment>()
    const { user, editComment } = await open({
      getThread: () => Promise.resolve(thread([mine()])),
      editComment: () => hold.promise,
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('changed')
    await user.click(save())
    const form = box().closest('form') as HTMLFormElement
    expect(form.getAttribute('aria-busy')).toBe('true')
    expect(box().disabled).toBe(true)
    expect(save().disabled).toBe(true)
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Cancel' }).disabled).toBe(true)
    fireEvent.submit(form)
    fireEvent.submit(form)
    expect(editComment).toHaveBeenCalledTimes(1)
    hold.resolve(mine({ body: 'changed' }))
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
    expect(editComment).toHaveBeenCalledTimes(1)
  })
})

describe('server errors', () => {
  /** Edits to 'my new words' against a failing PATCH; `after` is what the thread shows from the second fetch on. */
  async function failing(error: Error, after?: () => Comment[]) {
    let fetches = 0
    const ctx = await open({
      getThread: () => {
        fetches += 1
        return Promise.resolve(thread(fetches > 1 && after ? after() : [others, mine()]))
      },
      editComment: () => Promise.reject(error),
    })
    await ctx.user.click(screen.getByRole('button', { name: 'Edit' }))
    type('my new words')
    await ctx.user.click(save())
    await screen.findByRole('alert')
    return ctx
  }

  it.each([0, 500, 503])(
    '%i: unreachable message, text kept, focus on the alert, no refetch, retry sends the same revision',
    async (status) => {
      const { user, editComment, getThread } = await failing(fail(status))
      const alert = screen.getByRole('alert')
      expect(alert.textContent).toBe(UNREACHABLE)
      expect(document.activeElement).toBe(alert)
      expect(box().value).toBe('my new words')
      expect(box().disabled).toBe(false)
      expect(getThread).toHaveBeenCalledTimes(1)
      await user.click(save())
      await waitFor(() => {
        expect(editComment).toHaveBeenCalledTimes(2)
      })
      expect(editComment.mock.calls[1]).toEqual(editComment.mock.calls[0])
    },
  )

  it('400 shows the server message as text, never as markup', async () => {
    await failing(fail(400, '<b>too</b> long'))
    const alert = screen.getByRole('alert')
    expect(alert.textContent).toBe('<b>too</b> long')
    expect(alert.querySelector('b')).toBeNull()
    expect(box().value).toBe('my new words')
  })

  it.each([
    [403, 'You can no longer edit this comment.'],
    [404, 'This comment has been removed.'],
  ])('%i: its own message and the thread is refetched (the comment is still shown as mine)', async (status, text) => {
    const { getThread } = await failing(fail(status))
    expect(screen.getByRole('alert').textContent).toBe(text)
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
  })

  it('an unknown status is the generic message and does not refetch', async () => {
    const { getThread } = await failing(fail(429))
    expect(screen.getByRole('alert').textContent).toBe(GENERIC)
    expect(getThread).toHaveBeenCalledTimes(1)
  })

  it('a non-ApiFailure error is the generic message', async () => {
    await failing(new Error('boom'))
    expect(screen.getByRole('alert').textContent).toBe(GENERIC)
  })

  it('410: "This comment has been removed." and a refetch', async () => {
    const { getThread } = await failing(fail(410))
    expect(screen.getByRole('alert').textContent).toBe('This comment has been removed.')
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
  })

  it('410 followed by a refetch that shows a placeholder closes the editor', async () => {
    const { getThread } = await failing(fail(410), () => [others, placeholder('deleted')])
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
    expect(screen.getByText('[deleted]')).toBeTruthy()
  })
})

describe('a 409 conflict', () => {
  it('keeps the text, shows the current version above it, and the next Save sends the new revision', async () => {
    let current = mine({ revision: 1, body: 'my words' })
    const { user, editComment, getThread } = await open({
      getThread: () => Promise.resolve(thread([others, current])),
      editComment: (_id, body, expected) => {
        if (expected !== current.revision) return Promise.reject(fail(409))
        current = mine({ revision: expected + 1, body, edited_at: '2026-12-09T12:00:00Z' })
        return Promise.resolve(current)
      },
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    // someone else (another tab) edits meanwhile
    current = mine({ revision: 2, body: 'their **version**', edited_at: '2026-12-08T12:00:00Z' })
    type('my version')
    await user.click(save())
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(EDIT_CONFLICT)
    expect(editComment).toHaveBeenLastCalledWith(current.id, 'my version', 1)
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    expect(box().value).toBe('my version')
    const label = await screen.findByText('Current version')
    const region = label.parentElement as HTMLElement
    expect(region.querySelector('strong')?.textContent).toBe('version')
    expect(region.textContent).toContain('their version')
    // the next Save replaces it, sending the revision the user has now seen
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(2)
    })
    expect(editComment).toHaveBeenLastCalledWith(current.id, 'my version', 2)
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
    expect(bodies()).toContain('my version')
  })

  it('shows no "Current version" before a conflict', async () => {
    const { user } = await open({ getThread: () => Promise.resolve(thread([mine()])) })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    expect(screen.queryByText('Current version')).toBeNull()
  })

  it('the current version is inert when it holds hostile text', async () => {
    let current = mine()
    const { user } = await open({
      getThread: () => Promise.resolve(thread([current])),
      editComment: () => Promise.reject(fail(409)),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    current = mine({
      revision: 2,
      body: '<img src=x onerror=alert(1)> [a](javascript:alert(2)) <script>alert(3)</script>',
      edited_at: '2026-12-08T12:00:00Z',
    })
    type('mine')
    await user.click(save())
    const label = await screen.findByText('Current version')
    const region = label.parentElement as HTMLElement
    expectInert(region)
    expect(region.querySelector('a')).toBeNull()
    expect(region.textContent).toContain('<img src=x onerror=alert(1)>')
  })
})

describe('a 401', () => {
  async function editWith401() {
    const ctx = await open({
      getThread: () => Promise.resolve(thread([others, mine({ revision: 3 })])),
      editComment: () => Promise.reject(fail(401)),
    })
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'half a reply' } })
    await ctx.user.click(screen.getByRole('button', { name: 'Edit' }))
    type('half an edit')
    await ctx.user.click(save())
    await screen.findByText('sign-in page')
    return ctx
  }

  it('keeps the edit and the reply, ends the session with the notice and no error', async () => {
    await editWith401()
    expect(screen.getByTestId('where').textContent).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
    expect(screen.getByTestId('notice').textContent).toBe('Your session has ended. Sign in again.')
    expect(screen.queryByRole('alert')).toBeNull()
    expect(stored(EDIT_KEY)).toMatchObject({
      accession: ACC,
      threadId: T1,
      commentId: mine().id,
      baseRevision: 3,
      body: 'half an edit',
    })
    expect(stored(REPLY_KEY)).toMatchObject({ body: 'half a reply' })
  })

  it('after signing in the editor reopens once with the kept text and base revision, and the slot is gone', async () => {
    const { user, editComment } = await editWith401()
    await user.click(screen.getByRole('button', { name: 'sign in again' }))
    await user.click(screen.getByRole('link', { name: 'back' }))
    await waitFor(() => {
      expect(box().value).toBe('half an edit')
    })
    expect(document.activeElement).toBe(box())
    expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
    expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' }).value).toBe('half a reply')
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(2)
    })
    expect(editComment).toHaveBeenLastCalledWith(mine().id, 'half an edit', 3)
  })

  it('a 401 while replying keeps the open edit too', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine()])),
      reply: () => Promise.reject(fail(401)),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('unsaved edit')
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'my reply' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText('sign-in page')
    expect(stored(EDIT_KEY)).toMatchObject({ commentId: mine().id, baseRevision: 1, body: 'unsaved edit' })
    expect(stored(REPLY_KEY)).toMatchObject({ body: 'my reply' })
  })

  it('a 401 while deleting another comment keeps the open edit', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine(), mine2()])),
      deleteComment: () => Promise.reject(fail(401)),
    })
    await user.click(editButtons()[0])
    type('unsaved edit')
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('sign-in page')
    expect(stored(EDIT_KEY)).toMatchObject({ commentId: mine().id, body: 'unsaved edit' })
  })

  it('a 401 on a reply with no edit open keeps no edit', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine()])),
      reply: () => Promise.reject(fail(401)),
    })
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'my reply' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText('sign-in page')
    expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
  })

  it('a closed editor is not kept by a later 401', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine()])),
      reply: () => Promise.reject(fail(401)),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('discard me')
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'my reply' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText('sign-in page')
    expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
  })
})

describe('restoring a kept edit', () => {
  const keptFor = (commentId: string, over: Record<string, unknown> = {}) => {
    sessionStorage.setItem(
      EDIT_KEY,
      JSON.stringify({
        accession: ACC,
        threadId: T1,
        commentId,
        baseRevision: 1,
        body: 'kept text',
        savedAt: Date.now(),
        ...over,
      }),
    )
  }

  it('opens the editor on a visible comment of mine with the kept text, and removes the slot', async () => {
    keptFor(mine().id)
    renderThread({ getThread: () => Promise.resolve(thread([others, mine()])) })
    await waitFor(() => {
      expect(box().value).toBe('kept text')
    })
    expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
    expect(editButtons()).toHaveLength(0)
  })

  it('restores exactly once in StrictMode, and not again after Cancel', async () => {
    keptFor(mine().id)
    const { user } = renderThread({ getThread: () => Promise.resolve(thread([others, mine()])), strict: true })
    await waitFor(() => {
      expect(box().value).toBe('kept text')
    })
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    expect(screen.getByRole('button', { name: 'Edit' })).toBeTruthy()
  })

  it('a moved revision surfaces as a 409 on Save, then shows the current version and sends the new revision', async () => {
    keptFor(mine().id, { baseRevision: 1 })
    const moved = mine({ revision: 2, body: 'moved on', edited_at: '2026-12-08T12:00:00Z' })
    const { user, editComment } = renderThread({
      getThread: () => Promise.resolve(thread([others, moved])),
      editComment: (_id, _body, expected) => (expected === 2 ? Promise.resolve(moved) : Promise.reject(fail(409))),
    })
    await waitFor(() => {
      expect(box().value).toBe('kept text')
    })
    await user.click(save())
    expect((await screen.findByRole('alert')).textContent).toBe(EDIT_CONFLICT)
    expect(editComment).toHaveBeenLastCalledWith(moved.id, 'kept text', 1)
    expect(await screen.findByText('Current version')).toBeTruthy()
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenLastCalledWith(moved.id, 'kept text', 2)
    })
  })

  it.each([
    ['no longer mine', () => mine({ mine: false })],
    ['deleted', () => placeholder('deleted')],
    ['hidden', () => placeholder('hidden')],
  ])('drops the draft when the comment is %s', async (_name, make) => {
    keptFor(mine().id)
    renderThread({ getThread: () => Promise.resolve(thread([others, make()])) })
    await screen.findByRole('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
    })
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
  })

  it('drops the draft when the comment is not in the thread', async () => {
    keptFor('00000000-0000-4000-8000-000000000077')
    renderThread({ getThread: () => Promise.resolve(thread([others, mine()])) })
    await screen.findByRole('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
    })
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
  })

  it('a draft of another thread is left alone and opens nothing', async () => {
    keptFor(mine().id, { threadId: '22222222-2222-4222-8222-222222222222' })
    renderThread({ getThread: () => Promise.resolve(thread([others, mine()])) })
    await screen.findByRole('textbox', { name: 'Reply' })
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    expect(sessionStorage.getItem(EDIT_KEY)).not.toBeNull()
  })

  it('a stale draft opens nothing', async () => {
    keptFor(mine().id, { savedAt: Date.now() - 2 * 60 * 60_000 })
    renderThread({ getThread: () => Promise.resolve(thread([others, mine()])) })
    await screen.findByRole('textbox', { name: 'Reply' })
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
  })

  it('signed out: nothing is restored and the draft is kept for after sign-in', async () => {
    keptFor(mine().id)
    renderThread({
      getThread: () => Promise.resolve(thread([others, mine({ mine: false })])),
      getSession: () => Promise.resolve(undefined),
    })
    await screen.findByText('body 1')
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    expect(sessionStorage.getItem(EDIT_KEY)).not.toBeNull()
  })
})
