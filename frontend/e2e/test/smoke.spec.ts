import { expect, test } from '../support/fixtures.ts'

const CSP =
  "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self' data:; worker-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"

test('the home page renders without CSP violations or console errors', async ({ page, baseURL }) => {
  const origin = new URL(baseURL ?? 'https://localhost:8443').origin
  const problems: string[] = []
  // Attached for the whole test; asserted at the end.
  page.on('console', (message) => {
    if (message.type() === 'error') problems.push(`console: ${message.text()}`)
  })
  page.on('pageerror', (error) => problems.push(`pageerror: ${error.message}`))
  page.on('requestfailed', (request) => {
    const url = new URL(request.url())
    // Same-origin requests the page asked for; a favicon probe is browser-initiated.
    if (url.origin === origin && url.pathname !== '/favicon.ico') {
      problems.push(`request failed: ${request.url()} (${request.failure()?.errorText ?? 'unknown'})`)
    }
  })

  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Genome Browser' })).toBeVisible()
  await page.waitForLoadState('load')

  expect(problems).toEqual([])
})

test('the home page response carries the security headers', async ({ page }) => {
  const response = await page.goto('/')
  expect(response?.status()).toBe(200)
  const headers = response?.headers() ?? {}
  expect(headers['content-security-policy']).toBe(CSP)
  expect(headers['strict-transport-security']).toBe('max-age=31536000')
  expect(headers['x-content-type-options']).toBe('nosniff')
  expect(headers['referrer-policy']).toBe('no-referrer')
})

test('the API is reachable through nginx', async ({ request }) => {
  const health = await request.get('/api/v1/health')
  expect(health.status()).toBe(200)
  expect(await health.json()).toEqual({ status: 'ok' })

  const assemblies = await request.get('/api/v1/assemblies')
  expect(assemblies.status()).toBe(200)
  const body = (await assemblies.json()) as { assemblies: { accession: string }[] }
  expect(body.assemblies.map((a) => a.accession)).toContain('GCF_000000001.1')
})

test('imported data files are served with immutable caching', async ({ request }) => {
  const response = await request.get('/data/GCF_000000001.1/sequence/genomic.fna.gz.fai')
  expect(response.status()).toBe(200)
  expect(response.headers()['cache-control']).toBe('public, max-age=31536000, immutable')
  expect((await response.text()).length).toBeGreaterThan(0)

  const missing = await request.get('/data/GCF_000000001.1/sequence/missing')
  expect(missing.status()).toBe(404)
  expect(missing.headers()['cache-control']).toBeUndefined()
})

test('logging in from the page sets a Secure, HttpOnly session cookie that /me accepts', async ({
  page,
  context,
  users,
}) => {
  await page.goto('/')
  // fetch from the page, so the browser sends its real Origin header.
  const login = await page.evaluate(async (user) => {
    const response = await fetch('/api/v1/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: user.email, password: user.password }),
    })
    return { status: response.status, body: (await response.json()) as unknown }
  }, users.alice)
  expect(login.status).toBe(200)
  expect(login.body).toMatchObject({ email: users.alice.email, display_name: users.alice.display_name })

  const cookies = (await context.cookies()).filter((c) => c.name === 'gb_session')
  expect(cookies).toHaveLength(1)
  expect(cookies[0]).toMatchObject({ secure: true, httpOnly: true, path: '/api' })

  const me = await page.evaluate(async () => {
    const response = await fetch('/api/v1/me')
    return { status: response.status, body: (await response.json()) as unknown }
  })
  expect(me.status).toBe(200)
  expect(me.body).toMatchObject({ email: users.alice.email })
})

test('without a session /me is 401', async ({ request }) => {
  const response = await request.get('/api/v1/me')
  expect(response.status()).toBe(401)
})

test('signedIn gives the context the seeded session', async ({ context, signedIn, users }) => {
  await signedIn(users.bob)
  const me = await context.request.get('/api/v1/me')
  expect(me.status()).toBe(200)
  expect(await me.json()).toMatchObject({ email: users.bob.email, display_name: users.bob.display_name })
})
