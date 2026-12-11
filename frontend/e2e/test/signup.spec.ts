import { createInvite } from '../support/invites.ts'
import { expect, test } from '../support/fixtures.ts'

// Sign-up is not a /login call, so it does not use the nginx login budget (only /api/v1/login is rate limited).
const unique = () => `${String(Date.now())}${Math.random().toString(36).slice(2, 8)}`
const PASSWORD = 'a long e2e passphrase'

test.describe('sign up', () => {
  // Each minting test runs `docker compose run cli` first, which takes several seconds.
  test.setTimeout(90_000)

  test('an invite link signs the new user up and lands on the home page signed in', async ({ page }) => {
    const email = `new-${unique()}@e2e.test`
    const token = createInvite(email)
    await page.goto('/')
    await page.goto(`/signup#invite=${token}`)
    await expect(page).toHaveTitle('Sign up · Genome Browser')
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Display name').fill('New Person')
    await page.getByLabel('Password', { exact: true }).fill(PASSWORD)
    await page.getByRole('checkbox', { name: /I accept the/ }).check()
    await page.getByRole('button', { name: 'Create account' }).click()
    await expect(page).toHaveURL(/\/$/)
    expect(new URL(page.url()).hash).toBe('')
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('New Person')
    // The invite fragment was replaced in history, not stacked.
    await page.goBack()
    await expect(page).not.toHaveURL(/signup/)
  })

  test('the same invite cannot be used twice: the second attempt shows the invite message', async ({ page }) => {
    const email = `used-${unique()}@e2e.test`
    const token = createInvite(email)
    await page.goto(`/signup#invite=${token}`)
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Display name').fill('First')
    await page.getByLabel('Password', { exact: true }).fill(PASSWORD)
    await page.getByRole('checkbox', { name: /I accept the/ }).check()
    await page.getByRole('button', { name: 'Create account' }).click()
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('First')

    // Anonymous again, in the same context: the CSP fixture covers it (a second context would not be covered).
    await page.context().clearCookies()
    await page.goto(`/signup#invite=${token}`)
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Display name').fill('Second')
    await page.getByLabel('Password', { exact: true }).fill(PASSWORD)
    await page.getByRole('checkbox', { name: /I accept the/ }).check()
    await page.getByRole('button', { name: 'Create account' }).click()
    const alert = page.getByRole('alert')
    await expect(alert).toContainText('invite link may be invalid, expired or used already')
    await expect(alert).toBeFocused()
    await expect(page).toHaveURL(new RegExp(`/signup#invite=${token}$`))
  })

  test('without an invite there is no form', async ({ page }) => {
    await page.goto('/signup')
    await expect(page.getByText(/needs an invite link from an administrator/)).toBeVisible()
    await expect(page.getByRole('button', { name: 'Create account' })).toHaveCount(0)
    await page.getByRole('link', { name: 'Sign in' }).last().click()
    await expect(page).toHaveURL(/\/signin$/)
  })

  test('client rules stop an empty submit before any request', async ({ page }) => {
    const requests: string[] = []
    page.on('request', (r) => {
      if (r.method() === 'POST') requests.push(r.url())
    })
    await page.goto(`/signup#invite=${'A'.repeat(43)}`)
    await page.getByRole('button', { name: 'Create account' }).click()
    await expect(page.getByText('Enter your email.')).toBeVisible()
    await expect(page.getByText('Accept the terms to create an account.')).toBeVisible()
    await expect(page.getByLabel('Email')).toBeFocused()
    expect(requests).toEqual([])
  })

  test('the terms page renders and is reachable from the form in a new tab', async ({ page, context }) => {
    await page.goto(`/signup#invite=${'A'.repeat(43)}`)
    const popup = context.waitForEvent('page')
    await page.getByRole('link', { name: 'terms' }).click()
    const terms = await popup
    await expect(terms.getByRole('heading', { level: 2, name: 'Terms' })).toBeVisible()
    await expect(terms).toHaveTitle('Terms · Genome Browser')
    await expect(terms.getByRole('link', { name: /CC BY 4\.0/ })).toHaveAttribute(
      'href',
      'https://creativecommons.org/licenses/by/4.0/',
    )
    await terms.close()
  })

  test('/terms renders directly', async ({ page }) => {
    await page.goto('/terms')
    await expect(page.getByRole('heading', { level: 2, name: 'Terms' })).toBeVisible()
    await expect(page.getByText(/Draft\./)).toBeVisible()
  })
})
