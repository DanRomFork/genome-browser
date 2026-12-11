import { expect, test } from '../support/fixtures.ts'
import { createInvite } from '../support/invites.ts'

const HOME_LOC = '/?assembly=GCF_000000001.1&loc=NC_000001.1%3A1..5000'

test.describe('account menu', () => {
  test('anonymous: Sign in, no /me request and no 401 anywhere', async ({ page, pageProblems }) => {
    const requests: string[] = []
    const unauthorised: string[] = []
    page.on('request', (r) => requests.push(new URL(r.url()).pathname))
    page.on('response', (r) => {
      if (r.status() === 401) unauthorised.push(r.url())
    })
    await page.goto('/')
    const nav = page.getByRole('navigation', { name: 'Account' })
    await expect(nav.getByRole('link', { name: 'Sign in' })).toBeVisible()
    await expect(nav.getByRole('button')).toHaveCount(0)
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
    await page.waitForLoadState('load')
    expect(requests).toContain('/api/v1/session')
    expect(requests).not.toContain('/api/v1/me')
    expect(unauthorised).toEqual([])
    expect(pageProblems).toEqual([])
  })

  test('the Sign in link keeps the current page as next', async ({ page }) => {
    await page.goto('/?loc=NC_000001.1:9000..9100')
    const href = await page.getByRole('link', { name: 'Sign in' }).getAttribute('href')
    expect(href).toMatch(/^\/signin\?next=/)
    const next = new URL(href ?? '', 'https://x.test').searchParams.get('next')
    expect(next).toContain('loc=NC_000001.1')
  })

  test('signed in: the header shows the display name and Sign out', async ({ page, signedIn, users }) => {
    await signedIn(users.alice)
    await page.goto('/')
    const nav = page.getByRole('navigation', { name: 'Account' })
    await expect(nav).toContainText(users.alice.display_name)
    await expect(nav.getByRole('button', { name: 'Sign out' })).toBeVisible()
    await expect(nav.getByRole('link', { name: 'Sign in' })).toHaveCount(0)
  })

  // Signing out ends the session on the server, so this test makes its own user by sign-up (a session, not a /login
  // call: see account-flow.spec.ts for the login budget). A seeded session would be signed out for every later spec.
  test('Sign out returns to Sign in on the same URL, and a reload stays signed out', async ({ page }) => {
    test.setTimeout(90_000)
    const email = `menu-${String(Date.now())}${Math.random().toString(36).slice(2, 8)}@e2e.test`
    await page.goto(`/signup#invite=${createInvite(email)}`)
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Display name').fill('Menu Person')
    await page.getByLabel('Password', { exact: true }).fill('a long e2e passphrase')
    await page.getByRole('checkbox', { name: /I accept the/ }).check()
    await page.getByRole('button', { name: 'Create account' }).click()
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('Menu Person')
    await page.goto(HOME_LOC)
    const nav = page.getByRole('navigation', { name: 'Account' })
    await expect(nav).toContainText('Menu Person')
    await nav.getByRole('button', { name: 'Sign out' }).click()
    await expect(nav.getByRole('link', { name: 'Sign in' })).toBeVisible()
    await expect(nav.getByRole('button')).toHaveCount(0)
    expect(new URL(page.url()).searchParams.get('assembly')).toBe('GCF_000000001.1')
    await page.reload()
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('button')).toHaveCount(0)
  })
})
