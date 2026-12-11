import { describe, expect, it } from 'vitest'
import { ApiFailure } from '../../src/api/errors'
import { send, sendNoContent } from '../../src/api/send'

const res = (status: number, headers: Record<string, string> = {}) => new Response(null, { status, headers })

describe('send', () => {
  it('returns the data of a successful result', async () => {
    await expect(send(undefined, () => Promise.resolve({ data: { a: 1 }, response: res(200) }))).resolves.toEqual({
      a: 1,
    })
  })

  it('throws an ApiFailure from the error body, keeping status and code', async () => {
    const failure = await send(undefined, () =>
      Promise.resolve({ error: { error: { code: 'conflict', message: 'taken' } }, response: res(409) }),
    ).catch((e: unknown) => e)
    expect(failure).toBeInstanceOf(ApiFailure)
    expect(failure).toMatchObject({ status: 409, code: 'conflict', message: 'taken' })
  })

  it('maps a rejected request to status 0', async () => {
    const failure = await send(undefined, () => Promise.reject(new TypeError('Failed to fetch'))).catch(
      (e: unknown) => e,
    )
    expect(failure).toMatchObject({ status: 0, message: 'Failed to fetch' })
  })
})

describe('sendNoContent', () => {
  it.each([200, 204])('resolves for status %i whatever the body', async (status) => {
    await expect(sendNoContent(() => Promise.resolve({ response: res(status) }))).resolves.toBeUndefined()
  })

  it('throws an ApiFailure with status, code and message for an error response', async () => {
    const failure = await sendNoContent(() =>
      Promise.resolve({ error: { error: { code: 'forbidden', message: 'No' } }, response: res(403) }),
    ).catch((e: unknown) => e)
    expect(failure).toBeInstanceOf(ApiFailure)
    expect(failure).toMatchObject({ status: 403, code: 'forbidden', message: 'No' })
  })

  it('an error without a body gets a generic message; Retry-After is kept', async () => {
    const failure = await sendNoContent(() => Promise.resolve({ response: res(429, { 'Retry-After': '6' }) })).catch(
      (e: unknown) => e,
    )
    expect(failure).toMatchObject({ status: 429, code: undefined, message: 'HTTP 429', retryAfter: 6 })
  })

  it('maps a rejected request to status 0', async () => {
    const failure = await sendNoContent(() => Promise.reject(new TypeError('offline'))).catch((e: unknown) => e)
    expect(failure).toMatchObject({ status: 0, message: 'offline' })
  })

  it('rethrows the abort of its own signal as is', async () => {
    const c = new AbortController()
    const reason = new DOMException('aborted', 'AbortError')
    c.abort(reason)
    const failure = await sendNoContent(() => Promise.reject(reason), c.signal).catch((e: unknown) => e)
    expect(failure).toBe(reason)
    expect(failure).not.toBeInstanceOf(ApiFailure)
  })
})
