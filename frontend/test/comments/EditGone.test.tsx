// @vitest-environment jsdom
import { fireEvent, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import type { Comment } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import { comment, renderThread, thread } from '../support/threadHarness'

const LOST = 'The comment you were editing can no longer be edited.'
const EDIT_KEY = 'gb.edit-draft'

beforeEach(() => {
  sessionStorage.clear()
})
afterEach(() => {
  sessionStorage.clear()
})

const others = comment(1)
const first = (over: Partial<Comment> = {}) => comment(2, { mine: true, body: 'first words', ...over })
const second = () => comment(3, { mine: true, body: 'second words' })
const placeholder = (status: 'deleted' | 'hidden') =>
  comment(2, { status, body: undefined, author: undefined, revision: undefined })

async function open(options: Parameters<typeof renderThread>[0]) {
  const ctx = renderThread(options)
  await screen.findByRole('textbox', { name: 'Reply' })
  return ctx
}
const box = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Edit comment' })
const type = (text: string) => {
  fireEvent.change(box(), { target: { value: text } })
}
const editButtons = () => screen.queryAllByRole('button', { name: 'Edit' })

describe('the edited comment is gone after a failed save', () => {
  it.each([
    [403, 'no longer mine', () => first({ mine: false })],
    [404, 'deleted', () => placeholder('deleted')],
    [410, 'hidden by a moderator', () => placeholder('hidden')],
  ])('%i (%s): the editor closes, an alert says so, and another comment can be edited', async (status, _n, after) => {
    let fetches = 0
    const { user, editComment } = await open({
      getThread: () => {
        fetches += 1
        return Promise.resolve(thread(fetches > 1 ? [others, after(), second()] : [others, first(), second()]))
      },
      editComment: (id) =>
        id === second().id ? Promise.resolve(second()) : Promise.reject(new ApiFailure(status, 'nope')),
    })
    await user.click(editButtons()[0])
    type('first changed')
    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    })
    expect(screen.getByText(LOST).getAttribute('role')).toBe('alert')
    // the other comment's Edit is enabled and works
    expect(editButtons()).toHaveLength(1)
    expect(editButtons()[0]?.hasAttribute('disabled')).toBe(false)
    await user.click(editButtons()[0])
    expect(box().value).toBe('second words')
    expect(screen.queryByText(LOST)).toBeNull()
    type('second changed')
    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => {
      expect(editComment).toHaveBeenLastCalledWith(second().id, 'second changed', 1)
    })
  })

  it('the same when the comment was the only editable one: no editor, alert shown, no Edit left', async () => {
    let fetches = 0
    const { user } = await open({
      getThread: () => {
        fetches += 1
        return Promise.resolve(thread([others, fetches > 1 ? placeholder('deleted') : first()]))
      },
      editComment: () => Promise.reject(new ApiFailure(404, 'nope')),
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('x')
    await user.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText(LOST)
    expect(editButtons()).toHaveLength(0)
    expect(screen.getByText('[deleted]')).toBeTruthy()
  })
})

describe('a moderator action arriving while an editor is open', () => {
  it.each([
    ['hides it', () => placeholder('hidden')],
    ['deletes it', () => placeholder('deleted')],
    ['takes it away from the viewer', () => first({ mine: false })],
  ])('closes the editor with the alert when the refresh shows a comment that %s', async (_n, after) => {
    let moderated = false
    const { user } = await open({
      getThread: () => Promise.resolve(thread(moderated ? [others, after(), second()] : [others, first(), second()])),
      reply: () => {
        moderated = true
        return Promise.resolve(comment(4, { mine: true }))
      },
    })
    await user.click(editButtons()[0])
    type('typed but not saved')
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'a reply' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText(LOST)
    expect(screen.queryByRole('textbox', { name: 'Edit comment' })).toBeNull()
    expect(editButtons().length).toBeGreaterThan(0)
  })

  it('an unrelated refresh leaves the editor and its text alone', async () => {
    let posted = false
    const { user } = await open({
      getThread: () =>
        Promise.resolve(thread(posted ? [others, first(), second(), comment(4)] : [others, first(), second()])),
      reply: () => {
        posted = true
        return Promise.resolve(comment(4))
      },
    })
    await user.click(editButtons()[0])
    type('typed text')
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'a reply' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText('body 4')
    expect(box().value).toBe('typed text')
    expect(screen.queryByText(LOST)).toBeNull()
  })

  it('the lost edit is not kept by a later 401', async () => {
    let moderated = false
    let replies = 0
    const { user } = await open({
      getThread: () => Promise.resolve(thread(moderated ? [others, placeholder('hidden')] : [others, first()])),
      reply: () => {
        replies += 1
        if (replies === 1) {
          moderated = true
          return Promise.resolve(comment(4))
        }
        return Promise.reject(new ApiFailure(401, 'no'))
      },
    })
    await user.click(screen.getByRole('button', { name: 'Edit' }))
    type('typed but not saved')
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'one' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText(LOST)
    await waitFor(() => {
      expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Reply' }).value).toBe('')
    })
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'two' } })
    await user.click(screen.getByRole('button', { name: 'Reply' }))
    await screen.findByText('sign-in page')
    expect(sessionStorage.getItem(EDIT_KEY)).toBeNull()
  })
})
