import { describe, expect, it, vi } from 'vitest'
import { httpAccountsApi } from '../../src/api/accounts'
import { createApiClient } from '../../src/api/client'
import { ApiFailure } from '../../src/api/errors'

const BASE = 'http://localhost/api/v1'
const me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-12-06T10:00:00Z' }

const json = (body: unknown, status = 200, headers: Record<string, string> = {}): Response =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
const noContent = (): Response => new Response(null, { status: 204 })

function setup(respond: (request: Request) => Response | Promise<Response>) {
  const stub = vi.fn((request: Request) =>
    request.signal.aborted ? Promise.reject(request.signal.reason as Error) : Promise.resolve(respond(request)),
  )
  const accounts = httpAccountsApi(createApiClient({ fetch: stub as unknown as typeof fetch, baseUrl: BASE }))
  return { stub, accounts }
}

async function sent(stub: ReturnType<typeof setup>['stub']) {
  const call = stub.mock.calls.at(-1)
  if (!call) throw new Error('fetch was not called')
  const request = call[0]
  const text = await request.clone().text()
  return {
    method: request.method,
    path: new URL(request.url).pathname,
    body: text === '' ? undefined : (JSON.parse(text) as unknown),
    contentType: request.headers.get('Content-Type'),
  }
}

const live = () => new AbortController().signal

describe('getSession', () => {
  it('GET /session; {} is anonymous', async () => {
    const { accounts, stub } = setup(() => json({}))
    await expect(accounts.getSession(live())).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({ method: 'GET', path: '/api/v1/session', body: undefined })
  })

  it('{user} is the user', async () => {
    const { accounts } = setup(() => json({ user: me }))
    await expect(accounts.getSession(live())).resolves.toEqual(me)
  })

  it('an aborted request rejects with the abort, not an ApiFailure', async () => {
    const { accounts } = setup(() => json({}))
    const c = new AbortController()
    c.abort()
    const failure: unknown = await accounts.getSession(c.signal).catch((e: unknown) => e)
    expect(failure).not.toBeInstanceOf(ApiFailure)
  })
})

describe('request shapes', () => {
  it('signUp: POST /signup with snake_case fields; 201 gives Me', async () => {
    const { accounts, stub } = setup(() => json(me, 201))
    await expect(
      accounts.signUp({
        inviteToken: 'tok',
        email: 'ann@example.org',
        displayName: 'Ann',
        password: 'a long passphrase',
        acceptTerms: true,
      }),
    ).resolves.toEqual(me)
    expect(await sent(stub)).toEqual({
      method: 'POST',
      path: '/api/v1/signup',
      contentType: 'application/json',
      body: {
        invite_token: 'tok',
        email: 'ann@example.org',
        display_name: 'Ann',
        password: 'a long passphrase',
        accept_terms: true,
      },
    })
  })

  it('logIn: POST /login with email and password; 200 gives Me', async () => {
    const { accounts, stub } = setup(() => json(me))
    await expect(accounts.logIn('ann@example.org', 'pw')).resolves.toEqual(me)
    expect(await sent(stub)).toMatchObject({
      method: 'POST',
      path: '/api/v1/login',
      body: { email: 'ann@example.org', password: 'pw' },
    })
  })

  it('logOut: POST /logout without a body; 204 resolves', async () => {
    const { accounts, stub } = setup(noContent)
    await expect(accounts.logOut()).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({ method: 'POST', path: '/api/v1/logout', body: undefined })
  })

  it('changePassword: POST /me/password with current_password and new_password', async () => {
    const { accounts, stub } = setup(noContent)
    await expect(accounts.changePassword('old', 'new')).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({
      method: 'POST',
      path: '/api/v1/me/password',
      body: { current_password: 'old', new_password: 'new' },
    })
  })

  it('resetPassword: POST /password-reset with reset_token and new_password', async () => {
    const { accounts, stub } = setup(noContent)
    await expect(accounts.resetPassword('rt', 'new')).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({
      method: 'POST',
      path: '/api/v1/password-reset',
      body: { reset_token: 'rt', new_password: 'new' },
    })
  })

  it('deleteMe: DELETE /me with the password in the body', async () => {
    const { accounts, stub } = setup(noContent)
    await expect(accounts.deleteMe('pw')).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({ method: 'DELETE', path: '/api/v1/me', body: { password: 'pw' } })
  })
})

describe('failures', () => {
  const apiError = (code: string, message: string) => ({ error: { code, message } })

  const operations: [string, (a: ReturnType<typeof setup>['accounts']) => Promise<unknown>][] = [
    ['signUp', (a) => a.signUp({ inviteToken: 't', email: 'e', displayName: 'n', password: 'p', acceptTerms: true })],
    ['logIn', (a) => a.logIn('e', 'p')],
    ['logOut', (a) => a.logOut()],
    ['changePassword', (a) => a.changePassword('o', 'n')],
    ['resetPassword', (a) => a.resetPassword('t', 'n')],
    ['deleteMe', (a) => a.deleteMe('p')],
  ]

  const statuses: [number, string][] = [
    [400, 'invalid_request'],
    [401, 'unauthenticated'],
    [403, 'forbidden'],
    [409, 'conflict'],
    [429, 'rate_limited'],
    [503, 'unavailable'],
  ]

  for (const [name, call] of operations) {
    it.each(statuses)(`${name}: %i keeps status, code and the server's message`, async (status, code) => {
      const { accounts } = setup(() => json(apiError(code, `message for ${code}`), status))
      const failure: unknown = await call(accounts).catch((e: unknown) => e)
      expect(failure).toBeInstanceOf(ApiFailure)
      const f = failure as ApiFailure
      expect({ status: f.status, code: f.code, message: f.message }).toEqual({
        status,
        code,
        message: `message for ${code}`,
      })
    })

    it(`${name}: a network failure is status 0`, async () => {
      const accounts = httpAccountsApi(
        createApiClient({
          fetch: (() => Promise.reject(new TypeError('Failed to fetch'))) as unknown as typeof fetch,
          baseUrl: BASE,
        }),
      )
      const failure: unknown = await call(accounts).catch((e: unknown) => e)
      expect(failure).toBeInstanceOf(ApiFailure)
      expect((failure as ApiFailure).status).toBe(0)
    })
  }

  it('a non-JSON error body (nginx 502) keeps the status with a generic message', async () => {
    const { accounts } = setup(() => new Response('<html>Bad Gateway</html>', { status: 502 }))
    const failure = (await accounts.logIn('e', 'p').catch((e: unknown) => e)) as ApiFailure
    expect(failure).toBeInstanceOf(ApiFailure)
    expect(failure.status).toBe(502)
    expect(failure.code).toBeUndefined()
    expect(failure.message).toBe('HTTP 502')
  })

  it('a 429 with Retry-After: 6 carries retryAfter 6 (nginx JSON body)', async () => {
    const { accounts } = setup(() => json(apiError('rate_limited', 'Slow down'), 429, { 'Retry-After': '6' }))
    const failure = (await accounts.logIn('e', 'p').catch((e: unknown) => e)) as ApiFailure
    expect(failure.status).toBe(429)
    expect(failure.code).toBe('rate_limited')
    expect(failure.retryAfter).toBe(6)
  })

  it('a 429 with Retry-After on a no-content operation carries retryAfter too', async () => {
    const { accounts } = setup(() => json(apiError('rate_limited', 'Slow down'), 429, { 'Retry-After': '30' }))
    const failure = (await accounts.deleteMe('p').catch((e: unknown) => e)) as ApiFailure
    expect(failure.retryAfter).toBe(30)
  })

  it.each(['Wed, 21 Oct 2026 07:28:00 GMT', 'soon', '-5', '1.5', '', '6 seconds'])(
    'Retry-After %j is not an integer, so retryAfter is undefined',
    async (value) => {
      const { accounts } = setup(() => json(apiError('rate_limited', 'Slow down'), 429, { 'Retry-After': value }))
      const failure = (await accounts.logIn('e', 'p').catch((e: unknown) => e)) as ApiFailure
      expect(failure.status).toBe(429)
      expect(failure.retryAfter).toBeUndefined()
    },
  )

  it('no Retry-After header leaves retryAfter undefined', async () => {
    const { accounts } = setup(() => json(apiError('rate_limited', 'Slow down'), 429))
    const failure = (await accounts.logIn('e', 'p').catch((e: unknown) => e)) as ApiFailure
    expect(failure.retryAfter).toBeUndefined()
  })
})
