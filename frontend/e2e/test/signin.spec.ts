import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

// Budget: nginx allows 10 logins a minute per IP (burst 10) and failed ones count. Per browser project the suite makes 5:
// smoke (1, alice), account-menu (1, bob), reset-password (1, its own user) and this spec (2, bob: one wrong password,
// one success). The spec signs in as bob;
// a new session does not end the seeded ones other specs use.
test.describe('sign-in page', () => {
  test('a wrong password shows the generic message, keeps the email, clears the password and focuses the alert', async ({
    page,
    users,
  }) => {
    await page.goto('/signin')
    await expect(page).toHaveTitle('Sign in · Genome Browser')
    await page.getByLabel('Email').fill(users.bob.email)
    await page.getByLabel('Password', { exact: true }).fill('definitely not the password')
    await page.getByRole('button', { name: 'Sign in' }).click()
    const alert = page.getByRole('alert')
    await expect(alert).toHaveText('Email or password is incorrect.')
    await expect(alert).toBeFocused()
    await expect(page.getByLabel('Email')).toHaveValue(users.bob.email)
    await expect(page.getByLabel('Password', { exact: true })).toHaveValue('')
    await expect(page).toHaveURL(/\/signin$/)
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
  })

  test('signing in lands on next, and the header shows the name', async ({ page, users }) => {
    const next = '/?assembly=GCF_000000001.1&loc=NC_000001.1:2001..3000'
    await page.goto(`/signin?next=${encodeURIComponent(next)}`)
    await page.getByLabel('Email').fill(users.bob.email)
    await page.getByLabel('Password', { exact: true }).fill(users.bob.password)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page).not.toHaveURL(/signin/)
    const url = new URL(page.url())
    expect(url.pathname).toBe('/')
    expect(url.searchParams.get('assembly')).toBe('GCF_000000001.1')
    expect(url.searchParams.get('loc')).toBe('NC_000001.1:2001..3000')
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText(users.bob.display_name)
    await expect(new LinearGenomeView(page, { trackId: 'annotations-ncbi-refseq-e2e' }).locationBox).toHaveValue(
      'NC_000001.1:2,001..3,000',
    )
    // The sign-in page is replaced, not stacked: Back leaves the app's history.
    await page.goBack()
    await expect(page).not.toHaveURL(/signin/)
  })

  test('visiting /signin while signed in redirects to next', async ({ page, signedIn, users }) => {
    await signedIn(users.alice)
    await page.goto('/signin?next=%2F%3Floc%3DNC_000002.1%3A1..100')
    await expect(page).toHaveURL(/loc=NC_000002\.1/)
    await expect(page.getByRole('navigation', { name: 'Account' })).toContainText(users.alice.display_name)
  })
})
