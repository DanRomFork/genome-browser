// @vitest-environment jsdom
import { fireEvent, screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { Comment, Thread } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { EDIT_CONFLICT, EDIT_CONFLICT_CHECKING, EDIT_CONFLICT_UNAVAILABLE } from '../../src/comments/messages'
import { comment, deferred, renderThread, thread } from '../support/threadHarness'

const others = comment(1)
const mine = (revision: number, body: string) =>
  comment(2, { mine: true, body, revision, ...(revision > 1 ? { edited_at: '2026-12-08T12:00:00Z' } : {}) })

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}
const box = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Edit comment' })
const type = (text: string) => {
  fireEvent.change(box(), { target: { value: text } })
}
const save = () => screen.getByRole('button', { name: 'Save' })
const editorAlert = () => box().closest('form')?.querySelector('[role="alert"]')?.textContent

describe('409: waiting for the refetch', () => {
  it('says "Checking" until the newer revision is displayed, then shows the conflict and the current version', async () => {
    let fetches = 0
    const refetch = deferred<Thread>()
    const { user, editComment } = await open({
      getThread: () => {
        fetches += 1
        return fetches === 1 ? Promise.resolve(thread([others, mine(1, 'mine one')])) : refetch.promise
      },
      editComment: () => Promise.reject(new ApiFailure(409, 'stale')),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('my text')
    await user.click(save())
    await waitFor(() => {
      expect(editorAlert()).toBe(EDIT_CONFLICT_CHECKING)
    })
    expect(screen.queryByText('Current version')).toBeNull()
    expect(box().value).toBe('my text')
    refetch.resolve(thread([others, mine(2, 'their **new** text')]))
    await waitFor(() => {
      expect(editorAlert()).toBe(EDIT_CONFLICT)
    })
    const region = (await screen.findByText('Current version')).parentElement as HTMLElement
    expect(region.querySelector('strong')?.textContent).toBe('new')
    expect(box().value).toBe('my text')
    expect(editComment).toHaveBeenCalledTimes(1)
  })

  it('with a failing refetch: the unavailable message, and Save still sends the old base (another 409 is handled)', async () => {
    let fetches = 0
    const { user, editComment, getThread } = await open({
      getThread: () => {
        fetches += 1
        return fetches === 1
          ? Promise.resolve(thread([others, mine(1, 'mine one')]))
          : Promise.reject(new ApiFailure(500, 'down'))
      },
      editComment: () => Promise.reject(new ApiFailure(409, 'stale')),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('my text')
    await user.click(save())
    await waitFor(() => {
      expect(editorAlert()).toBe(EDIT_CONFLICT_UNAVAILABLE)
    })
    expect(screen.queryByText('Current version')).toBeNull()
    expect(box().value).toBe('my text')
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(2)
    })
    expect(editComment.mock.calls.map((c) => c[2])).toEqual([1, 1])
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(3)
    })
    await waitFor(() => {
      expect(editorAlert()).toBe(EDIT_CONFLICT_UNAVAILABLE)
    })
    expect(box().value).toBe('my text')
  })

  it('after a conflict Save sends the displayed revision, and a later refresh with an even newer one is sent and shown instead', async () => {
    let current: Comment = mine(1, 'mine one')
    const { user, editComment } = await open({
      getThread: () => Promise.resolve(thread([others, current])),
      reply: () => {
        current = mine(3, 'the third version')
        return Promise.resolve(comment(4))
      },
      editComment: (_id, _body, expected) =>
        expected === current.revision ? Promise.resolve(current) : Promise.reject(new ApiFailure(409, 'stale')),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    current = mine(2, 'the second version')
    type('my text')
    await user.click(save())
    await waitFor(() => {
      expect(editorAlert()).toBe(EDIT_CONFLICT)
    })
    expect((await screen.findByText('Current version')).parentElement?.textContent).toContain('the second version')
    // while the user reads it, a third version appears
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'hi' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await waitFor(() => {
      expect((screen.getByText('Current version').parentElement as HTMLElement).textContent).toContain(
        'the third version',
      )
    })
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(2)
    })
    expect(editComment.mock.calls.map((c) => c[2])).toEqual([1, 3])
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
  })

  it('a second Save after the displayed version is sent with that revision, and a further 409 shows the next one', async () => {
    let current: Comment = mine(1, 'mine one')
    let step = 0
    const { user, editComment } = await open({
      getThread: () => Promise.resolve(thread([others, current])),
      editComment: () => {
        step += 1
        current = mine(step + 1, `version ${String(step + 1)}`)
        return Promise.reject(new ApiFailure(409, 'stale'))
      },
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('my text')
    await user.click(save())
    await screen.findByText('Current version')
    await user.click(save())
    await waitFor(() => {
      expect(editComment).toHaveBeenCalledTimes(2)
    })
    expect(editComment.mock.calls.map((c) => c[2])).toEqual([1, 2])
    await waitFor(() => {
      expect((screen.getByText('Current version').parentElement as HTMLElement).textContent).toContain('version 3')
    })
    expect(editorAlert()).toBe(EDIT_CONFLICT)
  })
})
