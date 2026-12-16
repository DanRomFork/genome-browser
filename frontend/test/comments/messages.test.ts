import { describe, expect, it } from 'vitest'
import { ApiFailure } from '../../src/api/errors'
import {
  commentFailureMessage,
  EDIT_CONFLICT,
  EDIT_CONFLICT_CHECKING,
  EDIT_CONFLICT_UNAVAILABLE,
  editFailureMessage,
} from '../../src/comments/messages'

const failure = (status: number, message = 'server text', retryAfter?: number) =>
  new ApiFailure(status, message, undefined, retryAfter === undefined ? undefined : { retryAfter })

const RETRYABLE = 'Something went wrong. Try again.'
const UNREACHABLE = 'Could not reach the server. Check your connection and try again.'
const COULD_NOT = 'Could not post. Try again.'
const GONE = 'This thread has been removed.'
const NO_THREAD = 'This thread does not exist.'

describe('commentFailureMessage', () => {
  it.each(['thread', 'reply'] as const)('status 0 (no response) is unreachable for a %s', (action) => {
    expect(commentFailureMessage(failure(0), action)).toBe(UNREACHABLE)
  })

  it.each([500, 502, 504, 599])('status %i is unreachable', (status) => {
    expect(commentFailureMessage(failure(status), 'thread')).toBe(UNREACHABLE)
    expect(commentFailureMessage(failure(status), 'reply')).toBe(UNREACHABLE)
  })

  it('503 is the annotation-unavailable message, not the generic 5xx one', () => {
    const want = 'The annotation for this feature is not available right now. Try again later.'
    expect(commentFailureMessage(failure(503), 'thread')).toBe(want)
    expect(commentFailureMessage(failure(503), 'reply')).toBe(want)
  })

  it.each(['thread', 'reply'] as const)('400 shows the server message verbatim for a %s', (action) => {
    expect(commentFailureMessage(failure(400, 'The part does not exist on this feature.'), action)).toBe(
      'The part does not exist on this feature.',
    )
  })

  it('403 is the generic message', () => {
    expect(commentFailureMessage(failure(403), 'thread')).toBe(RETRYABLE)
    expect(commentFailureMessage(failure(403), 'reply')).toBe(RETRYABLE)
  })

  it('404: a reply means the thread does not exist; a thread create is a generic failure', () => {
    expect(commentFailureMessage(failure(404), 'reply')).toBe(NO_THREAD)
    expect(commentFailureMessage(failure(404), 'thread')).toBe(COULD_NOT)
  })

  it('409 is "Could not post" for both', () => {
    expect(commentFailureMessage(failure(409), 'thread')).toBe(COULD_NOT)
    expect(commentFailureMessage(failure(409), 'reply')).toBe(COULD_NOT)
  })

  it('410: a thread create was removed; a reply means the thread is gone', () => {
    expect(commentFailureMessage(failure(410), 'thread')).toBe('This comment was removed.')
    expect(commentFailureMessage(failure(410), 'reply')).toBe(GONE)
  })

  it('defaults to the thread wording', () => {
    expect(commentFailureMessage(failure(410))).toBe('This comment was removed.')
  })

  it.each([
    [1, '1 second'],
    [45, '45 seconds'],
    [60, '1 minute'],
    [61, '2 minutes'],
    [900, '15 minutes'],
    [0, 'a little while'],
    [undefined, 'a little while'],
  ])('429 with retryAfter %s waits %s', (seconds, wait) => {
    const want = `You have posted many comments in the last hour. Try again in ${wait}.`
    expect(commentFailureMessage(failure(429, 'x', seconds), 'thread')).toBe(want)
    expect(commentFailureMessage(failure(429, 'x', seconds), 'reply')).toBe(want)
  })

  it('other 4xx and non-ApiFailure errors are the generic message', () => {
    expect(commentFailureMessage(failure(418), 'thread')).toBe(RETRYABLE)
    expect(commentFailureMessage(new Error('boom'), 'thread')).toBe(RETRYABLE)
    expect(commentFailureMessage('weird', 'reply')).toBe(RETRYABLE)
    expect(commentFailureMessage(undefined)).toBe(RETRYABLE)
  })

  it('never leaks the server message except for 400', () => {
    for (const status of [0, 401, 403, 404, 409, 410, 429, 500, 503]) {
      expect(commentFailureMessage(failure(status, 'SECRET stack trace'), 'thread')).not.toContain('SECRET')
    }
  })
})

describe('editFailureMessage', () => {
  it.each([0, 500, 502, 599])('status %i is unreachable', (status) => {
    expect(editFailureMessage(failure(status))).toBe(UNREACHABLE)
  })

  it('400 shows the server message verbatim', () => {
    expect(editFailureMessage(failure(400, 'Comments are limited to 10000 characters.'))).toBe(
      'Comments are limited to 10000 characters.',
    )
  })

  it('409 is the conflict message', () => {
    expect(editFailureMessage(failure(409))).toBe(EDIT_CONFLICT)
    expect(EDIT_CONFLICT).toContain('current version is shown above')
  })

  it.each([404, 410])('%i says the comment was removed', (status) => {
    expect(editFailureMessage(failure(status))).toBe('This comment has been removed.')
  })

  it('403 says the viewer can no longer edit it', () => {
    expect(editFailureMessage(failure(403))).toBe('You can no longer edit this comment.')
  })

  it('the conflict messages differ and the checking one does not claim a current version is shown', () => {
    expect(EDIT_CONFLICT_CHECKING).toContain('Checking')
    expect(EDIT_CONFLICT_UNAVAILABLE).toContain('could not be loaded')
    expect(new Set([EDIT_CONFLICT, EDIT_CONFLICT_CHECKING, EDIT_CONFLICT_UNAVAILABLE]).size).toBe(3)
  })

  it.each([418, 429])('%i is the generic message', (status) => {
    expect(editFailureMessage(failure(status))).toBe(RETRYABLE)
  })

  it('a non-ApiFailure error is the generic message', () => {
    expect(editFailureMessage(new Error('boom'))).toBe(RETRYABLE)
    expect(editFailureMessage(undefined)).toBe(RETRYABLE)
  })
})
