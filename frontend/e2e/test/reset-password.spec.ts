import { expect, test } from '../support/fixtures.ts'
import { createInvite, createResetLink } from '../support/invites.ts'

// Login budget: nginx allows 10 logins a minute per IP (burst 10), failed ones included. Form logins per browser
// project: smoke 1 + account-menu 1 + signin 2 + reset-password 1 = 5. Sign-up and reset are not /login calls.
const unique = () => `${String(Date.now())}${Math.random().toString(36).slice(2, 8)}`
const OLD = 'the first e2e passphrase'
const NEW = 'a brand new e2e passphrase'

test.describe('reset password', () => {
  // Minting an invite and a reset link each runs `docker compose run cli`.
  test.setTimeout(120_000)

  test('a reset link sets a new password, lands on /signin signed out, the new password works, the link is single use', async ({
    page,
  }) => {
    // A user of this spec's own, so the seeded alice and bob keep their sessions and passwords.
    const email = `reset-${unique()}@e2e.test`
    const invite = createInvite(email)
    await page.goto(`/signup#invite=${invite}`)
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Display name').fill('Reset Person')
    await page.getByLabel('Password', { exact: true }).fill(OLD)
    await page.getByRole('checkbox', { name: /I accept the/ }).check()
    await page.getByRole('button', { name: 'Create account' }).click()
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('Reset Person')

    const token = createResetLink(email)
    await page.goto(`/reset-password#token=${token}`)
    await expect(page).toHaveTitle('Reset password · Genome Browser')
    await page.getByLabel('New password').fill(NEW)
    await page.getByRole('button', { name: 'Set new password' }).click()

    await expect(page).toHaveURL(/\/signin$/)
    await expect(page.getByRole('status').filter({ hasText: 'Your password has been changed' })).toBeVisible()
    // The reset ended this browser's session.
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()

    // The new password signs in (one form login).
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Password', { exact: true }).fill(NEW)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText('Reset Person')

    // The same link again: the 400 message, and nothing changes.
    await page.goto(`/reset-password#token=${token}`)
    await page.getByLabel('New password').fill('yet another e2e passphrase')
    await page.getByRole('button', { name: 'Set new password' }).click()
    const alert = page.getByRole('alert')
    await expect(alert).toContainText('This reset link is invalid, has expired or was used already')
    await expect(alert).toBeFocused()
    await expect(page).toHaveURL(new RegExp(`/reset-password#token=${token}$`))
  })

  test('without a link there is no form', async ({ page }) => {
    await page.goto('/reset-password')
    await expect(page.getByText(/needs a reset link from an administrator/)).toBeVisible()
    await expect(page.getByLabel('New password')).toHaveCount(0)
  })

  test('the client rules stop a short password before any request', async ({ page }) => {
    const posts: string[] = []
    page.on('request', (r) => {
      if (r.method() === 'POST') posts.push(r.url())
    })
    await page.goto(`/reset-password#token=${'A'.repeat(43)}`)
    await page.getByLabel('New password').fill('short')
    await page.getByRole('button', { name: 'Set new password' }).click()
    await expect(page.getByText('Use at least 12 characters.')).toBeVisible()
    await expect(page.getByLabel('New password')).toBeFocused()
    expect(posts).toEqual([])
  })
})
