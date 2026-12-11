import type { Page } from '@playwright/test'
import { baseURL } from '../support/base-url.ts'
import { expect, test } from '../support/fixtures.ts'
import { inviteLink, resetLink } from '../support/invites.ts'

// One user through the whole account life cycle, with every link minted by the real admin CLI and opened as printed.
//
// This spec is the documented exception to "sign in with the signedIn fixture": it tests the forms. Its form logins
// (nginx allows 10 a minute per IP, burst 10, failed ones counted): three successful sign-ins and one failing one at
// the end = 4. Per browser project the suite makes 7: smoke 1 + signin 2 + this spec 4. Sign-up, reset and change
// password are not /login calls.
const unique = () => `${String(Date.now())}${Math.random().toString(36).slice(2, 8)}`
const P1 = 'the first e2e passphrase'
const P2 = 'the second e2e passphrase'
const P3 = 'the third e2e passphrase'
const NAME = 'Flow Person'

// Navigating away from the genome page cancels its loads in flight; that is not a failure. Firefox reports one such
// abort inside JBrowse as a console error whose only text is an object handle (seen at '/', source Palette-*.js).
const ABORTED = /ERR_ABORTED|NS_BINDING_ABORTED|cancelled|JSHandle@object/i

const nav = (page: Page) => page.getByRole('navigation', { name: 'Account' })

async function signIn(page: Page, email: string, password: string): Promise<void> {
  await page.goto('/signin')
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
}

test('invite, sign up, sign out, sign in, change password, reset link, delete: one user, real links', async ({
  page,
  pageProblems,
}) => {
  // Four CLI containers (two links, each a JVM start) plus the browser steps.
  test.setTimeout(300_000)
  const email = `flow-${unique()}@e2e.test`

  // 1. The printed invite link, opened verbatim.
  const invite = inviteLink(email)
  expect(invite.startsWith(`${baseURL}/signup#invite=`)).toBe(true)
  await page.goto(invite)
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Display name').fill(NAME)
  await page.getByLabel('Password', { exact: true }).fill(P1)
  await page.getByRole('checkbox', { name: /I accept the/ }).check()
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(nav(page)).toContainText(NAME)

  // 2. Sign out, then sign in through the form (login 1).
  await nav(page).getByRole('button', { name: 'Sign out' }).click()
  await expect(nav(page).getByRole('link', { name: 'Sign in' })).toBeVisible()
  await signIn(page, email, P1)
  await expect(nav(page)).toContainText(NAME)

  // 3. Change the password on the account page; this session stays valid.
  await nav(page).getByRole('link', { name: 'Account' }).click()
  await expect(page.getByRole('heading', { level: 2, name: 'Account' })).toBeVisible()
  const change = page.locator('section', { has: page.getByRole('heading', { name: 'Change password' }) })
  await change.getByLabel('Current password').fill(P1)
  await change.getByLabel('New password').fill(P2)
  await change.getByRole('button', { name: 'Change password' }).click()
  await expect(change.getByText('Your password has been changed. Other devices have been signed out.')).toBeVisible()
  await expect(nav(page)).toContainText(NAME)

  // 4. Sign out and sign in with the changed password (login 2).
  await nav(page).getByRole('button', { name: 'Sign out' }).click()
  await expect(page).toHaveURL(/\/$/)
  await signIn(page, email, P2)
  await expect(nav(page)).toContainText(NAME)

  // 5. The printed reset link, opened verbatim, sets a third password and ends this session.
  const reset = resetLink(email)
  expect(reset.startsWith(`${baseURL}/reset-password#token=`)).toBe(true)
  await page.goto(reset)
  await page.getByLabel('New password').fill(P3)
  await page.getByRole('button', { name: 'Set new password' }).click()
  await expect(page).toHaveURL(/\/signin$/)
  await expect(page.getByRole('status').filter({ hasText: 'Your password has been changed' })).toBeVisible()
  await expect(nav(page).getByRole('link', { name: 'Sign in' })).toBeVisible()

  // 6. Sign in with the reset password (login 3), the old ones no longer being the point.
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password', { exact: true }).fill(P3)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(nav(page)).toContainText(NAME)

  // 7. Delete the account: back on / with the banner, signed out.
  await nav(page).getByRole('link', { name: 'Account' }).click()
  const del = page.locator('section', { has: page.getByRole('heading', { name: 'Delete account' }) })
  await del.getByLabel('Password', { exact: true }).fill(P3)
  await del.getByRole('button', { name: 'Delete my account' }).click()
  await expect(page.getByRole('status').filter({ hasText: 'Your account has been deleted.' })).toBeVisible()
  expect(new URL(page.url()).pathname).toBe('/')
  await expect(nav(page).getByRole('link', { name: 'Sign in' })).toBeVisible()

  // 8. The deleted credentials fail (login 4). The 401 logs a console error by design: drop what it added, nothing else.
  const mark = pageProblems.length
  await signIn(page, email, P3)
  await expect(page.getByRole('alert')).toHaveText('Email or password is incorrect.')
  const deliberate = pageProblems.splice(mark)
  for (const problem of deliberate.filter((p) => !ABORTED.test(p)))
    expect(problem).toMatch(/401|Unauthorized|status of 4/i)
  expect(pageProblems.filter((p) => !ABORTED.test(p))).toEqual([])
})
