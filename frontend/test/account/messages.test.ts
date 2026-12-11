import { describe, expect, it } from 'vitest'
import { ApiFailure } from '../../src/api/errors'
import { signInFailureMessage } from '../../src/account/messages'

const failure = (status: number, message = 'server text', code?: string, retryAfter?: number) =>
  new ApiFailure(status, message, code, retryAfter === undefined ? undefined : { retryAfter })

describe('signInFailureMessage', () => {
  it('401 is a fixed message, whatever the server said', () => {
    expect(signInFailureMessage(failure(401, 'Email or password is incorrect'))).toBe('Email or password is incorrect.')
    expect(signInFailureMessage(failure(401, 'No account for ann@example.org', 'unauthenticated'))).toBe(
      'Email or password is incorrect.',
    )
  })

  it.each([
    [6, 'Too many sign-in attempts. Try again in 6 seconds.'],
    [1, 'Too many sign-in attempts. Try again in 1 second.'],
    [120, 'Too many sign-in attempts. Try again in 120 seconds.'],
    [0, 'Too many sign-in attempts. Try again in a little while.'],
  ])('429 with retryAfter %i', (seconds, want) => {
    expect(signInFailureMessage(failure(429, 'x', 'rate_limited', seconds))).toBe(want)
  })

  it('429 without retryAfter', () => {
    expect(signInFailureMessage(failure(429, 'x', 'rate_limited'))).toBe(
      'Too many sign-in attempts. Try again in a little while.',
    )
  })

  it('status 0 is a connection message', () => {
    expect(signInFailureMessage(failure(0, 'Failed to fetch'))).toBe(
      'Could not reach the server. Check your connection and try again.',
    )
  })

  it.each([400, 403, 404, 500, 502, 503])('%i is the generic message, never the server text', (status) => {
    expect(signInFailureMessage(failure(status, 'secret server detail'))).toBe('Something went wrong. Try again.')
  })

  it.each([new Error('boom'), 'text', undefined, null, 42])('a non-ApiFailure (%j) is the generic message', (e) => {
    expect(signInFailureMessage(e)).toBe('Something went wrong. Try again.')
  })
})
