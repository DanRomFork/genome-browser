import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { createInvite } from '../support/invites.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

// Login budget: nginx allows 10 logins a minute per IP (burst 10), failed ones included. Form logins per browser
// project: smoke 1 + account-menu 1 + signin 2 + reset-password 1 + this spec 1 (the deleted account) = 6. The wrong
// current password below is a change-password call, not /login, but counts toward that account's own 5-per-15-minutes
// limit, so each test keeps to one wrong attempt on its own fresh user.
const unique = () => `${String(Date.now())}${Math.random().toString(36).slice(2, 8)}`
const PASSWORD = 'the first e2e passphrase'
const CHANGED = 'a changed e2e passphrase'

async function signUp(page: Page, name: string): Promise<{ email: string }> {
  const email = `acct-${unique()}@e2e.test`
  const token = createInvite(email)
  await page.goto(`/signup#invite=${token}`)
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Display name').fill(name)
  await page.getByLabel('Password', { exact: true }).fill(PASSWORD)
  await page.getByRole('checkbox', { name: /I accept the/ }).check()
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page.getByRole('navigation', { name: 'Account' })).toContainText(name)
  return { email }
}

test.describe('account page', () => {
  // Each test mints an invite with `docker compose run cli` first.
  test.setTimeout(120_000)

  test('anonymous visitors are sent to sign in and back', async ({ page }) => {
    await page.goto('/account')
    await expect(page).toHaveURL(/\/signin\?next=%2Faccount$/)
  })

  test('shows the account, changes the password (wrong current first), and stays signed in', async ({ page }) => {
    const { email } = await signUp(page, 'Account Person')
    await page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Account' }).click()
    await expect(page).toHaveURL(/\/account$/)
    await expect(page.getByRole('heading', { level: 2, name: 'Account' })).toBeVisible()
    await expect(page.getByRole('definition').filter({ hasText: email })).toBeVisible()
    await expect(page.getByRole('definition').filter({ hasText: 'Account Person' })).toBeVisible()

    const form = page.locator('section', { has: page.getByRole('heading', { name: 'Change password' }) })
    await form.getByLabel('Current password').fill('definitely not my password')
    await form.getByLabel('New password').fill(CHANGED)
    await form.getByRole('button', { name: 'Change password' }).click()
    await expect(form.getByText('Current password is incorrect.')).toBeVisible()
    await expect(form.getByLabel('Current password')).toBeFocused()
    await expect(form.getByLabel('Current password')).toHaveValue('')

    await form.getByLabel('Current password').fill(PASSWORD)
    await form.getByRole('button', { name: 'Change password' }).click()
    await expect(form.getByText('Your password has been changed. Other devices have been signed out.')).toBeVisible()
    await expect(form.getByLabel('Current password')).toHaveValue('')
    await expect(form.getByLabel('New password')).toHaveValue('')

    // This session stays valid.
    await page.reload()
    await expect(page.getByRole('heading', { level: 2, name: 'Account' })).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('Account Person')
  })

  test('deleting the account lands on / with a notice that stays, signed out; the credentials no longer work', async ({
    page,
  }) => {
    const { email } = await signUp(page, 'Doomed Person')
    await page.goto('/account')
    const form = page.locator('section', { has: page.getByRole('heading', { name: 'Delete account' }) })
    await expect(form).toContainText('shown as written by "deleted user"')
    await form.getByLabel('Password', { exact: true }).fill(PASSWORD)
    await form.getByRole('button', { name: 'Delete my account' }).click()

    await expect(page).toHaveURL(/\/(\?.*)?$/)
    expect(new URL(page.url()).pathname).toBe('/')
    const banner = page.getByRole('status').filter({ hasText: 'Your account has been deleted.' })
    await expect(banner).toBeVisible()
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()

    // The genome page mirrors the view into the URL about 300 ms after it loads (a replace navigation). The banner
    // must survive that.
    const view = new LinearGenomeView(page, { trackId: 'annotations-ncbi-refseq-e2e' })
    await view.waitForFeatures()
    await expect.poll(() => new URL(page.url()).searchParams.get('loc')).not.toBeNull()
    await page.waitForTimeout(1_000)
    await expect(banner).toBeVisible()

    // Still signed out after a reload (and the one-off banner is gone).
    await page.reload()
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
    await expect(page.getByRole('status').filter({ hasText: 'Your account has been deleted.' })).toHaveCount(0)

    // The deleted account's credentials fail (the one form login of this spec).
    await page.goto('/signin')
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Password', { exact: true }).fill(PASSWORD)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page.getByRole('alert')).toHaveText('Email or password is incorrect.')
  })
})
