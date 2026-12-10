import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ANNOTATION_TRACK = 'annotations-ncbi-refseq-e2e'

const params = (page: Page) => new URL(page.url()).searchParams
const historyLength = (page: Page) => page.evaluate(() => history.length)
/** The location box text as the URL spells it: no thousands separators. */
const boxLoc = async (view: LinearGenomeView) => (await view.locationBox.inputValue()).trim().replaceAll(',', '')

async function open(page: Page): Promise<LinearGenomeView> {
  await page.goto('/')
  const view = new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })
  await view.waitForFeatures()
  await expect(view.locationBox).toHaveValue('NC_000001.1:1..5,000')
  return view
}

/** Wait until the URL's loc equals what the box shows (the URL lags the view by the 300 ms debounce); both sides are re-read each try. */
async function expectUrlFollows(page: Page, view: LinearGenomeView): Promise<string> {
  await expect(async () => {
    expect(params(page).get('loc')).toBe(await boxLoc(view))
  }).toPass()
  return params(page).get('loc') ?? ''
}

/** Wait until the URL's loc has stopped changing for 600 ms (two debounce periods). */
async function settled(page: Page): Promise<string> {
  let last = params(page).get('loc')
  await expect(async () => {
    const before = params(page).get('loc')
    await page.waitForTimeout(600)
    expect(params(page).get('loc')).toBe(before)
    last = before
  }).toPass()
  return last ?? ''
}

const parse = (loc: string) => {
  const m = /^(.+):(\d+)\.\.(\d+)$/.exec(loc)
  if (!m?.[1] || !m[2] || !m[3]) throw new Error(`bad loc ${loc}`)
  return { ref: m[1], start: Number(m[2]), end: Number(m[3]) }
}
/** The same place within a small tolerance: JBrowse may re-round the edges on load. */
function expectSameRegion(actual: string, expected: string): void {
  const a = parse(actual)
  const e = parse(expected)
  expect(a.ref).toBe(e.ref)
  expect(Math.abs(a.start - e.start)).toBeLessThanOrEqual(5)
  expect(Math.abs(a.end - e.end)).toBeLessThanOrEqual(5)
}

test.describe('the URL follows the view', () => {
  test('after a gene search, loc matches the location box and assembly is present', async ({ page }) => {
    const view = await open(page)
    await view.search('orxD')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1' && r.end - r.start <= 2000)
    const loc = await expectUrlFollows(page, view)
    expect(loc).toMatch(/^NC_000002\.1:\d+\.\.\d+$/)
    expect(params(page).get('assembly')).toBe('GCF_000000001.1')
  })

  test('panning updates loc', async ({ page }) => {
    const view = await open(page)
    await view.search('orxD')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1' && r.end - r.start <= 2000)
    await view.waitForBlocks()
    const before = await expectUrlFollows(page, view)
    await view.pan(200)
    await expect.poll(() => params(page).get('loc')).not.toBe(before)
    await settled(page)
    await expectUrlFollows(page, view)
  })

  test('search and pan add no history entries', async ({ page }) => {
    const view = await open(page)
    const initial = await historyLength(page)
    await view.search('orxD')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1' && r.end - r.start <= 2000)
    await view.waitForBlocks()
    const afterSearch = await expectUrlFollows(page, view)
    expect(await historyLength(page)).toBe(initial)
    await view.pan(200)
    await expect.poll(() => params(page).get('loc')).not.toBe(afterSearch)
    await settled(page)
    await expectUrlFollows(page, view)
    expect(await historyLength(page)).toBe(initial)
  })

  test('reload keeps the region', async ({ page }) => {
    const view = await open(page)
    await view.search('orxD')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1' && r.end - r.start <= 2000)
    await view.waitForBlocks()
    const loc = await expectUrlFollows(page, view)
    await page.reload()
    const reloaded = new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })
    await reloaded.waitForFeatures()
    expectSameRegion(await boxLoc(reloaded), loc)
  })

  test('the copied URL opens the same region in a new page', async ({ page, context }) => {
    const view = await open(page)
    await view.search('orxD')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1' && r.end - r.start <= 2000)
    await view.waitForBlocks()
    const loc = await expectUrlFollows(page, view)
    const other = await context.newPage()
    await other.goto(page.url())
    const otherView = new LinearGenomeView(other, { trackId: ANNOTATION_TRACK })
    await otherView.waitForFeatures()
    expectSameRegion(await boxLoc(otherView), loc)
    await other.close()
  })

  test('the off-assembly notice stays after the view has rewritten the URL', async ({ page }) => {
    await page.goto('/?loc=NC_000001.1:9000..9100')
    const view = new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })
    await view.waitForFeatures()
    const notice = page.getByRole('status').filter({ hasText: 'is not on this assembly' })
    await expect(notice).toContainText('NC_000001.1:9000..9100')
    await view.pan(200)
    await expect.poll(() => params(page).get('loc')).not.toBe('NC_000001.1:9000..9100')
    await settled(page)
    await expect(notice).toContainText('NC_000001.1:9000..9100')
  })
})
