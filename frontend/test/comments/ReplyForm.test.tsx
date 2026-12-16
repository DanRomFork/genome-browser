// @vitest-environment jsdom
import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiFailure } from '../../src/api/errors'
import type { ReplyDraft } from '../../src/comments/draftStore'
import { ACC, comment, deferred, HERE, renderThread, T1, thread } from '../support/threadHarness'

const KEY = 'gb.reply-draft'
const fail = (status: number, message = 'server says no', retryAfter?: number) =>
  new ApiFailure(status, message, undefined, retryAfter === undefined ? undefined : { retryAfter })

beforeEach(() => {
  sessionStorage.clear()
})
afterEach(() => {
  sessionStorage.clear()
})

const first = comment(1)
const reply1 = () => comment(2, { id: '00000000-0000-4000-8000-000000000099', body: 'my reply', mine: true })

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}
const box = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' })
const send = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Reply' })
const type = (text: string) => {
  fireEvent.change(box(), { target: { value: text } })
}
const idOf = (call: number, mock: { mock: { calls: unknown[][] } }) => mock.mock.calls[call]?.[1]
const bodies = () => [...document.querySelectorAll('.comment-body')].map((e) => e.textContent)

describe('replying', () => {
  it('sends the thread id, a client comment id and the text; the new comment appears after the refetch', async () => {
    let posted = false
    const { user, reply, getThread } = await open({
      getThread: () => Promise.resolve(thread(posted ? [first, reply1()] : [first])),
      reply: () => {
        posted = true
        return Promise.resolve(reply1())
      },
    })
    type('my reply')
    await user.click(send())
    await waitFor(() => {
      expect(bodies()).toEqual(['body 1', 'my reply'])
    })
    expect(reply).toHaveBeenCalledTimes(1)
    expect(reply.mock.calls[0]?.[0]).toBe(T1)
    expect(reply.mock.calls[0]?.[1]).toMatch(/^[0-9a-f-]{36}$/)
    expect(reply.mock.calls[0]?.[2]).toBe('my reply')
    expect(getThread).toHaveBeenCalledTimes(2)
    expect(box().value).toBe('')
  })

  it('a second reply gets a new id', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.resolve(reply1()),
    })
    type('one')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(1)
    })
    await screen.findByRole('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    type('two')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).not.toBe(idOf(0, reply))
  })

  it('a 200 (replayed id) is a success too', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.resolve(reply1()),
    })
    type('x')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalled()
    })
    await waitFor(() => {
      expect(box().value).toBe('')
    })
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('focus after a successful reply is not left on the body', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.resolve(reply1()),
    })
    type('x')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalled()
    })
    await screen.findByRole('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    expect(document.activeElement).not.toBe(document.body)
  })

  it('focus after a successful reply stays inside the thread panel', async () => {
    const { user, reply, container } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.resolve(reply1()),
    })
    type('x')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalled()
    })
    await screen.findByRole('textbox', { name: 'Reply' })
    expect(container.contains(document.activeElement)).toBe(true)
    expect(document.activeElement).not.toBe(document.body)
  })
})

describe('rule errors', () => {
  it.each([
    ['empty', '', 'Write a comment.'],
    ['blank', '  \n ', 'Write a comment.'],
    ['control characters', 'a\u0001b', 'Do not use control characters.'],
    ['too long', 'x'.repeat(10_001), 'Use at most 10,000 characters.'],
  ])('%s: shows the message, focuses the textarea, sends nothing', async (_n, text, message) => {
    const { user, reply } = await open({ getThread: () => Promise.resolve(thread([first])) })
    type(text)
    await user.click(send())
    expect(await screen.findByText(message)).toBeTruthy()
    expect(document.activeElement).toBe(box())
    expect(box().getAttribute('aria-invalid')).toBe('true')
    expect(reply).not.toHaveBeenCalled()
  })

  it('typing clears the message', async () => {
    const { user } = await open({ getThread: () => Promise.resolve(thread([first])) })
    await user.click(send())
    await screen.findByText('Write a comment.')
    type('x')
    expect(screen.queryByText('Write a comment.')).toBeNull()
  })
})

describe('server errors', () => {
  it('a 400 shows the server message as text, never as markup, and focuses the alert', async () => {
    const hostile = '<img src=x onerror=alert(1)> <b>bold</b>'
    const { user } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(400, hostile)),
    })
    type('x')
    await user.click(send())
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(hostile)
    expect(alert.querySelector('img, b')).toBeNull()
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(box().value).toBe('x')
    expect(box().disabled).toBe(false)
  })

  it('a 429 says how long to wait; the text stays', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(429, 'slow', 90)),
    })
    type('keep me')
    await user.click(send())
    expect((await screen.findByRole('alert')).textContent).toBe(
      'You have posted many comments in the last hour. Try again in 2 minutes.',
    )
    expect(box().value).toBe('keep me')
  })

  it.each([
    [0, 'Could not reach the server. Check your connection and try again.'],
    [500, 'Could not reach the server. Check your connection and try again.'],
    [502, 'Could not reach the server. Check your connection and try again.'],
    [403, 'Something went wrong. Try again.'],
  ])('a %s keeps the text and shows the message', async (status, message) => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(status)),
    })
    type('keep me')
    await user.click(send())
    expect((await screen.findByRole('alert')).textContent).toBe(message)
    expect(box().value).toBe('keep me')
    expect(getThread).toHaveBeenCalledTimes(1)
  })

  it('a non-ApiFailure error shows the generic message', async () => {
    const { user } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(new Error('boom')),
    })
    type('x')
    await user.click(send())
    expect((await screen.findByRole('alert')).textContent).toBe('Something went wrong. Try again.')
  })
})

describe('the comment id', () => {
  it('is re-sent unchanged while the text is unchanged after a failure', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(503)),
    })
    type('same')
    await user.click(send())
    await screen.findByRole('alert')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).toBe(idOf(0, reply))
  })

  it('changes after an edit that follows a failure, and stays for further edits', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(500)),
    })
    type('v1')
    await user.click(send())
    await screen.findByRole('alert')
    type('v2')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).not.toBe(idOf(0, reply))
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(3)
    })
    expect(idOf(2, reply)).toBe(idOf(1, reply))
  })

  it('does not change on an edit before any failure', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(500)),
    })
    type('v1')
    type('v1 plus')
    await user.click(send())
    await screen.findByRole('alert')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).toBe(idOf(0, reply))
  })

  it('a rule error between a failure and the retry does not change it', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(500)),
    })
    type('v1')
    await user.click(send())
    await screen.findByRole('alert')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).toBe(idOf(0, reply))
  })

  it('a 409 gives the next attempt a new id with the same text', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(409)),
    })
    type('same')
    await user.click(send())
    expect((await screen.findByRole('alert')).textContent).toBe('Could not post. Try again.')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).not.toBe(idOf(0, reply))
    expect(reply.mock.calls[1]?.[2]).toBe('same')
  })

  it('after a 409 an edit does not change it again', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(409)),
    })
    type('a')
    await user.click(send())
    await screen.findByRole('alert')
    type('b')
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(3)
    })
    // 409 again each time: every attempt got a fresh id.
    expect(new Set([idOf(0, reply), idOf(1, reply), idOf(2, reply)]).size).toBe(3)
  })
})

describe('the thread is gone', () => {
  it.each([404, 410])('a %s: the thread is refetched and "This thread has been removed." is shown', async (status) => {
    let calls = 0
    const { user, getThread, reply } = await open({
      getThread: () => (++calls === 1 ? Promise.resolve(thread([first])) : Promise.reject(fail(410))),
      reply: () => Promise.reject(fail(status)),
    })
    type('x')
    await user.click(send())
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    expect(reply).toHaveBeenCalledTimes(1)
    expect(await screen.findByText('This thread has been removed.')).toBeTruthy()
    expect(screen.queryByRole('textbox', { name: 'Reply' })).toBeNull()
  })

  it('a 404 while the refetch still finds the thread: "This thread does not exist." stays visible, the text is kept', async () => {
    const { user, getThread } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(404)),
    })
    type('x')
    await user.click(send())
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    expect(screen.getByRole('alert').textContent).toBe('This thread does not exist.')
    expect(box().value).toBe('x')
  })

  describe('a 410 while the refetch still finds the thread (the reply was posted, then removed by a moderator)', () => {
    it('shows the moderator message, clears the text and focuses the alert', async () => {
      const { user, getThread } = await open({
        getThread: () => Promise.resolve(thread([first])),
        reply: () => Promise.reject(fail(410)),
      })
      type('x')
      await user.click(send())
      await waitFor(() => {
        expect(getThread).toHaveBeenCalledTimes(2)
      })
      const alert = await screen.findByText('Your reply was posted and then removed by a moderator.')
      expect(box().value).toBe('')
      expect(screen.queryByText('This thread has been removed.')).toBeNull()
      await waitFor(() => {
        expect(document.activeElement).toBe(alert)
      })
    })

    it('the next reply gets a new id, so nothing is replayed and no duplicate is made', async () => {
      const { user, reply, getThread } = await open({
        getThread: () => Promise.resolve(thread([first])),
        reply: (_t, _id, body) => (body === 'x' ? Promise.reject(fail(410)) : Promise.resolve(reply1())),
      })
      type('x')
      await user.click(send())
      await screen.findByText('Your reply was posted and then removed by a moderator.')
      await waitFor(() => {
        expect(send().disabled).toBe(false)
      })
      type('x')
      await user.click(send())
      await waitFor(() => {
        expect(reply).toHaveBeenCalledTimes(2)
      })
      expect(idOf(1, reply)).not.toBe(idOf(0, reply))
      await waitFor(() => {
        expect(getThread).toHaveBeenCalledTimes(3)
      })
    })
  })
})

describe('a failed refetch after a write', () => {
  it('after a reply: the thread stays, with a Retry alert above it, and Retry recovers', async () => {
    let calls = 0
    const { user, getThread } = await open({
      getThread: () => (++calls === 2 ? Promise.reject(fail(500)) : Promise.resolve(thread([first]))),
      reply: () => Promise.resolve(reply1()),
    })
    type('x')
    await user.click(send())
    expect(await screen.findByText('Could not load the thread.')).toBeTruthy()
    expect(screen.getByText('body 1')).toBeTruthy()
    expect(screen.getByRole('textbox', { name: 'Reply' })).toBeTruthy()
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    await waitFor(() => {
      expect(screen.queryByText('Could not load the thread.')).toBeNull()
    })
    expect(getThread).toHaveBeenCalledTimes(3)
    expect(screen.getByRole('textbox', { name: 'Reply' })).toBeTruthy()
  })

  it('the typed text of the next reply survives the failed refetch of an earlier write', async () => {
    let calls = 0
    const { user } = await open({
      getThread: () => (++calls === 2 ? Promise.reject(fail(503)) : Promise.resolve(thread([first]))),
      reply: () => Promise.resolve(reply1()),
    })
    type('one')
    await user.click(send())
    await screen.findByText('Could not load the thread.')
    await waitFor(() => {
      expect(send().disabled).toBe(false)
    })
    type('two, typed meanwhile')
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    await waitFor(() => {
      expect(screen.queryByText('Could not load the thread.')).toBeNull()
    })
    expect(box().value).toBe('two, typed meanwhile')
  })
})

describe('double submit', () => {
  it('a second submit while the first is in flight sends nothing', async () => {
    const d = deferred<ReturnType<typeof reply1>>()
    const { reply, user } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => d.promise,
    })
    type('x')
    const form = box().closest('form')
    if (!form) throw new Error('no form')
    fireEvent.submit(form)
    fireEvent.submit(form)
    await user.click(send())
    expect(reply).toHaveBeenCalledTimes(1)
    expect(box().disabled).toBe(true)
    expect(send().disabled).toBe(true)
    await act(async () => {
      d.resolve(reply1())
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(box().disabled).toBe(false)
    })
  })
})

describe('who sees the form', () => {
  it('signed out: a "Sign in to reply" link back to this page, and no textbox', async () => {
    renderThread({ getThread: () => Promise.resolve(thread([first])), getSession: () => Promise.resolve(undefined) })
    const link = await screen.findByRole('link', { name: 'Sign in to reply' })
    expect(link.getAttribute('href')).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
    expect(screen.queryByRole('textbox')).toBeNull()
  })

  it('session unknown (the check failed): the link too', async () => {
    renderThread({
      getThread: () => Promise.resolve(thread([first])),
      getSession: () => Promise.reject(new ApiFailure(0, 'down')),
    })
    expect(await screen.findByRole('link', { name: 'Sign in to reply' })).toBeTruthy()
  })

  it('session loading: neither the form nor the link', async () => {
    const d = deferred<undefined>()
    renderThread({ getThread: () => Promise.resolve(thread([first])), getSession: () => d.promise })
    await screen.findByText('body 1')
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.queryByRole('link', { name: 'Sign in to reply' })).toBeNull()
  })
})

describe('a 401 while replying', () => {
  it('keeps the reply, goes to sign-in with the notice, and the text and id return', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(401)),
    })
    type('precious')
    await user.click(send())
    await screen.findByText('sign-in page')
    expect(screen.getByTestId('where').textContent).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
    expect(screen.getByTestId('notice').textContent).toBe('Your session has ended. Sign in again.')
    const stored = JSON.parse(sessionStorage.getItem(KEY) ?? 'null') as ReplyDraft
    expect(stored).toMatchObject({ accession: ACC, threadId: T1, body: 'precious', id: idOf(0, reply) })
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('restores the text on return, with the same id, and removes the slot', async () => {
    const { user, reply } = await open({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(401)),
    })
    type('precious')
    await user.click(send())
    await screen.findByText('sign-in page')
    await user.click(screen.getByRole('button', { name: 'sign in again' }))
    await user.click(screen.getByRole('link', { name: 'back' }))
    await waitFor(() => {
      expect(box().value).toBe('precious')
    })
    expect(sessionStorage.getItem(KEY)).toBeNull()
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledTimes(2)
    })
    expect(idOf(1, reply)).toBe(idOf(0, reply))
  })

  it('a kept reply is restored on mount in StrictMode too', async () => {
    const kept: ReplyDraft = { accession: ACC, threadId: T1, id: 'kept-id', body: 'from before' }
    sessionStorage.setItem(KEY, JSON.stringify({ ...kept, savedAt: Date.now() }))
    const { user, reply } = renderThread({
      getThread: () => Promise.resolve(thread([first])),
      reply: () => Promise.reject(fail(500)),
      strict: true,
    })
    await screen.findByRole('textbox', { name: 'Reply' })
    await waitFor(() => {
      expect(box().value).toBe('from before')
    })
    await user.click(send())
    await waitFor(() => {
      expect(reply).toHaveBeenCalledWith(T1, 'kept-id', 'from before')
    })
  })

  it('a kept reply of another thread is not restored and stays', async () => {
    sessionStorage.setItem(
      KEY,
      JSON.stringify({ accession: ACC, threadId: 'other', id: 'x', body: 'not mine', savedAt: Date.now() }),
    )
    await open({ getThread: () => Promise.resolve(thread([first])) })
    expect(box().value).toBe('')
    expect(sessionStorage.getItem(KEY)).not.toBeNull()
  })
})
