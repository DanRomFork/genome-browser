// @vitest-environment jsdom
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiFailure } from '../../src/api/errors'
import type { ReplyDraft } from '../../src/comments/draftStore'
import { ACC, comment, deferred, HERE, renderThread, T1, thread } from '../support/threadHarness'

const fail = (status: number, message = 'server says no') => new ApiFailure(status, message)

beforeEach(() => {
  sessionStorage.clear()
})
afterEach(() => {
  sessionStorage.clear()
})

const others = comment(1)
const mine = comment(2, { mine: true, body: 'my words' })
const GENERIC = 'Something went wrong. Try again.'
const UNREACHABLE = 'Could not reach the server. Check your connection and try again.'

const deleteButtons = () => screen.queryAllByRole('button', { name: 'Delete' })

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}

describe('which comments offer Delete', () => {
  it('only visible comments that are mine', async () => {
    await open({
      getThread: () =>
        Promise.resolve(
          thread([
            comment(1),
            comment(2, { mine: true }),
            comment(3, { status: 'deleted', body: '', author: undefined, mine: false }),
            comment(4, { status: 'hidden', body: '', author: undefined, mine: false }),
            comment(5, { mine: true }),
          ]),
        ),
    })
    const articles = [...document.querySelectorAll('article')]
    expect(articles).toHaveLength(5)
    const has = articles.map((a) => within(a).queryByRole('button', { name: 'Delete' }) !== null)
    expect(has).toEqual([false, true, false, false, true])
  })

  it('a placeholder never has Delete even if `mine` were set on it', async () => {
    await open({
      getThread: () =>
        Promise.resolve(thread([others, comment(3, { status: 'deleted', body: '', author: undefined, mine: true })])),
    })
    expect(deleteButtons()).toHaveLength(0)
    expect(screen.getByText('[deleted]')).toBeTruthy()
  })

  it('signed out: nobody sees Delete (the server never marks mine)', async () => {
    renderThread({ getThread: () => Promise.resolve(thread([others])), getSession: () => Promise.resolve(undefined) })
    await screen.findByText('body 1')
    expect(deleteButtons()).toHaveLength(0)
  })
})

describe('the confirmation', () => {
  it('Delete asks first and sends nothing; Cancel goes back', async () => {
    const { user, deleteComment } = await open({ getThread: () => Promise.resolve(thread([others, mine])) })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    const group = screen.getByRole('group', { name: 'Delete this comment?' })
    expect(group.textContent).toContain('Delete this comment?')
    expect(deleteComment).not.toHaveBeenCalled()
    await user.click(within(group).getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('group')).toBeNull()
    expect(screen.getByRole('button', { name: 'Delete' })).toBeTruthy()
    expect(deleteComment).not.toHaveBeenCalled()
  })

  it('confirming deletes that comment by id and refetches the thread', async () => {
    let gone = false
    const { user, deleteComment, getThread } = await open({
      getThread: () =>
        Promise.resolve(
          thread(gone ? [others, comment(2, { status: 'deleted', body: '', author: undefined })] : [others, mine]),
        ),
      deleteComment: () => {
        gone = true
        return Promise.resolve()
      },
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    expect(await screen.findByText('[deleted]')).toBeTruthy()
    expect(deleteComment).toHaveBeenCalledExactlyOnceWith(mine.id)
    expect(getThread).toHaveBeenCalledTimes(2)
    expect(screen.queryByText('my words')).toBeNull()
    expect(deleteButtons()).toHaveLength(0)
  })

  it('a double click on the confirming Delete sends one request', async () => {
    const d = deferred<undefined>()
    const { user, deleteComment } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => d.promise,
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    const confirm = within(screen.getByRole('group')).getByRole('button', { name: 'Delete' })
    await user.dblClick(confirm)
    expect(deleteComment).toHaveBeenCalledTimes(1)
    expect((confirm as HTMLButtonElement).disabled).toBe(true)
    await act(async () => {
      d.resolve(undefined)
      await Promise.resolve()
    })
  })
})

describe('the last visible comment', () => {
  it('a 410 on the refetch shows "This thread has been removed."', async () => {
    let gone = false
    const { user } = await open({
      getThread: () => (gone ? Promise.reject(fail(410)) : Promise.resolve(thread([mine]))),
      deleteComment: () => {
        gone = true
        return Promise.resolve()
      },
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    expect(await screen.findByText('This thread has been removed.')).toBeTruthy()
    expect(screen.queryByRole('textbox', { name: 'Reply' })).toBeNull()
    expect(screen.queryByText('my words')).toBeNull()
  })
})

describe('focus after a delete', () => {
  it('lands on the thread heading once the thread is back', async () => {
    let gone = false
    const { user } = await open({
      getThread: () =>
        Promise.resolve(
          thread(gone ? [others, comment(2, { status: 'deleted', body: '', author: undefined })] : [others, mine]),
        ),
      deleteComment: () => {
        gone = true
        return Promise.resolve()
      },
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('[deleted]')
    const heading = screen.getByRole('heading', { level: 4 })
    await waitFor(() => {
      expect(document.activeElement).toBe(heading)
    })
  })
})

describe('delete failures', () => {
  // 403 and 404 refetch the thread, which replaces the alert: see the tests on the message still being visible below.
  it.each([
    [0, UNREACHABLE],
    [500, UNREACHABLE],
  ])('a %s shows its message in a focused alert', async (status, message) => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(status)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(message)
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(screen.queryByRole('group')).toBeNull()
  })

  it.each([0, 500])('a %s does not refetch and keeps the comment and Delete', async (status) => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(status)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByRole('alert')
    expect(getThread).toHaveBeenCalledTimes(1)
    expect(screen.getByText('my words')).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Delete' })).toBeTruthy()
  })

  it('Delete works again after a failure, and starting over clears the message', async () => {
    const { user, deleteComment } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(500)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByRole('alert')
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    expect(screen.queryByRole('alert')).toBeNull()
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByRole('alert')
    expect(deleteComment).toHaveBeenCalledTimes(2)
  })

  it.each([403, 404])('a %s refetches the thread', async (status) => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(status)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
  })

  it.each([403, 404])(
    'a %s: after the refetch finishes the error message is still visible to the user',
    async (status) => {
      const { user, getThread } = await open({
        getThread: () => Promise.resolve(thread([others, mine])),
        deleteComment: () => Promise.reject(fail(status)),
      })
      await user.click(screen.getByRole('button', { name: 'Delete' }))
      await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
      await waitFor(() => {
        expect(getThread).toHaveBeenCalledTimes(2)
      })
      await screen.findByText('my words')
      expect(screen.queryByText(GENERIC)).not.toBeNull()
    },
  )

  it('a 403: after the refetch focus is somewhere sensible, not on the body', async () => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(403)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    await screen.findByText('my words')
    expect(document.activeElement).not.toBe(document.body)
  })

  it('a 404 whose refetch says 410: the thread-removed message replaces the thread', async () => {
    let calls = 0
    const { user } = await open({
      getThread: () => (++calls === 1 ? Promise.resolve(thread([others, mine])) : Promise.reject(fail(410))),
      deleteComment: () => Promise.reject(fail(404)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    expect(await screen.findByText('This thread has been removed.')).toBeTruthy()
  })
})

describe('a 401 while deleting', () => {
  it('goes to sign-in with the notice and back to this page, without an error message', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(401)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('sign-in page')
    expect(screen.getByTestId('where').textContent).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
    expect(screen.getByTestId('notice').textContent).toBe('Your session has ended. Sign in again.')
    expect(screen.queryByRole('alert')).toBeNull()
  })
})

describe('a 401 while deleting with a reply typed', () => {
  const KEY = 'gb.reply-draft'
  async function deleteWith401() {
    const ctx = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(401)),
    })
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'half written' } })
    await ctx.user.click(screen.getByRole('button', { name: 'Delete' }))
    await ctx.user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('sign-in page')
    return ctx
  }

  it('keeps the typed reply, and it returns after signing in', async () => {
    const { user } = await deleteWith401()
    const stored = JSON.parse(sessionStorage.getItem(KEY) ?? 'null') as ReplyDraft
    expect(stored).toMatchObject({ accession: ACC, threadId: T1, body: 'half written' })
    await user.click(screen.getByRole('button', { name: 'sign in again' }))
    await user.click(screen.getByRole('link', { name: 'back' }))
    await waitFor(() => {
      expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' }).value).toBe('half written')
    })
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })

  it('keeps nothing when the reply box is empty', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([others, mine])),
      deleteComment: () => Promise.reject(fail(401)),
    })
    await user.click(screen.getByRole('button', { name: 'Delete' }))
    await user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('sign-in page')
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })
})

describe('a failed refetch after a delete', () => {
  const doomed = comment(2, { status: 'deleted', body: '', author: undefined })
  async function deleteThenFailRefetch() {
    let phase: 'before' | 'deleted' | 'recovered' = 'before'
    const ctx = await open({
      getThread: () => {
        if (phase === 'before') return Promise.resolve(thread([others, mine]))
        if (phase === 'deleted') return Promise.reject(fail(500))
        return Promise.resolve(thread([others, doomed]))
      },
      deleteComment: () => {
        phase = 'deleted'
        return Promise.resolve()
      },
      reply: () => Promise.resolve(comment(3, { mine: true })),
    })
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'typed text' } })
    await ctx.user.click(screen.getByRole('button', { name: 'Delete' }))
    await ctx.user.click(within(screen.getByRole('group')).getByRole('button', { name: 'Delete' }))
    await screen.findByText('Could not load the thread.')
    return { ...ctx, recover: () => (phase = 'recovered') }
  }

  it('keeps the thread and the typed reply under a Retry alert, and Retry recovers', async () => {
    const { user, recover } = await deleteThenFailRefetch()
    expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' }).value).toBe('typed text')
    expect(screen.getByRole('heading', { level: 4 })).toBeTruthy()
    recover()
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    expect(await screen.findByText('[deleted]')).toBeTruthy()
    expect(screen.queryByText('Could not load the thread.')).toBeNull()
    expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' }).value).toBe('typed text')
  })

  it('the focus request of the delete is spent: a later reply refetch leaves focus on the textarea', async () => {
    const { user, recover } = await deleteThenFailRefetch()
    recover()
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    await screen.findByText('[deleted]')
    expect(document.activeElement).not.toBe(screen.getByRole('heading', { level: 4 }))
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    const box = screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(box.disabled).toBe(false)
    })
    await waitFor(() => {
      expect(document.activeElement).toBe(box)
    })
  })
})
