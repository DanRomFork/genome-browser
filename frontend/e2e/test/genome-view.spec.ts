import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const SEQUENCE_TRACK = 'GCF_000000001.1-refseq'
const ANNOTATION_TRACK = 'annotations-ncbi-refseq-e2e'

const annotations = (page: Page) => new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })

test.describe('genome view', () => {
  test('the default page shows the assembly, both tracks, features and the first 5 kb', async ({
    page,
    pageProblems,
  }) => {
    await page.goto('/')
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
    await expect(page).toHaveTitle(/^Spikeus testensis .+ · Genome Browser$/)
    const view = annotations(page)
    await view.waitForFeatures()
    await expect(view.locationBox).toHaveValue('NC_000001.1:1..5,000')
    await expect(view.trackById(SEQUENCE_TRACK)).toBeVisible()
    await expect(view.trackById(ANNOTATION_TRACK)).toBeVisible()
    await expect(page.getByRole('status')).toHaveCount(0)
    await page.waitForLoadState('load')
    expect(pageProblems).toEqual([])
  })

  test('?loc opens at that location', async ({ page }) => {
    await page.goto('/?loc=NC_000002.1:2001..3000')
    const view = annotations(page)
    await expect(view.locationBox).toHaveValue('NC_000002.1:2,001..3,000')
    expect(await view.region()).toEqual({ refName: 'NC_000002.1', start: 2000, end: 3000 })
  })

  test('?loc with an alias lands on the canonical sequence', async ({ page }) => {
    await page.goto('/?loc=chr2:2001..3000')
    const view = annotations(page)
    await expect(view.locationBox).toHaveValue('NC_000002.1:2,001..3,000')
  })

  test('?loc beyond the sequence shows a notice and the default location', async ({ page }) => {
    await page.goto('/?loc=NC_000001.1:9000..9100')
    await expect(page.getByRole('status').filter({ hasText: 'is not on this assembly' })).toContainText(
      'NC_000001.1:9000..9100',
    )
    await expect(annotations(page).locationBox).toHaveValue('NC_000001.1:1..5,000')
  })

  test('an unknown assembly says so and the link opens the default', async ({ page }) => {
    await page.goto('/?assembly=GCF_999999999.1')
    await expect(page.getByText('Assembly GCF_999999999.1 is not available.')).toBeVisible()
    await page.getByRole('link', { name: 'Open the default assembly' }).click()
    await expect(page).toHaveURL(/\/$/)
    await expect(annotations(page).locationBox).toHaveValue('NC_000001.1:1..5,000')
  })

  test('an unknown path shows the not-found page', async ({ page }) => {
    const response = await page.goto('/nope')
    expect(response?.status()).toBe(200)
    await expect(page.getByRole('heading', { level: 2, name: 'Page not found' })).toBeVisible()
    await expect(page).toHaveTitle('Not found · Genome Browser')
    await page.getByRole('link', { name: 'Back to the genome view' }).click()
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
  })
})
