import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView, type Region } from './pages/linear-genome-view.ts'

const ANNOTATION_TRACK = 'annotations-ncbi-refseq-e2e'

// Gene intervals from test/fixtures/generate-tiny.mjs (0-based, half-open): orxA/B/C on NC_000001.1, orxD on NC_000002.1.
const ORX_A = { refName: 'NC_000001.1', start: 200, end: 1400 }
const ORX_B = { refName: 'NC_000001.1', start: 1100, end: 2300 }
const ORX_C = { refName: 'NC_000001.1', start: 3000, end: 3600 }
const ORX_D = { refName: 'NC_000002.1', start: 2000, end: 3000 }

// JBrowse pads the target, so check containment and a width bound, never exact coordinates.
const contains = (r: Region, t: Region) => r.refName === t.refName && r.start <= t.start && r.end >= t.end

async function open(page: Page): Promise<LinearGenomeView> {
  await page.goto('/')
  const view = new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })
  await view.waitForFeatures()
  await expect(view.locationBox).toHaveValue('NC_000001.1:1..5,000')
  return view
}

async function expectLanded(view: LinearGenomeView, target: Region, maxWidth: number): Promise<void> {
  // The width bound is part of the wait: the start view (1..5,000) already contains the NC_000001.1 genes.
  await view.waitForRegion((r) => contains(r, target) && r.end - r.start <= maxWidth)
  await view.waitForBlocks()
  await view.waitForFeatures()
}

test.describe('gene search', () => {
  test('search, then the view lands on the gene', async ({ page }) => {
    const view = await open(page)
    await view.search('orxD')
    await expectLanded(view, ORX_D, 2 * (ORX_D.end - ORX_D.start))
    expect((await view.region()).refName).toBe('NC_000002.1')
  })

  test('typing a prefix suggests the genes and a click navigates', async ({ page }) => {
    const view = await open(page)
    await view.locationBox.fill('orx')
    for (const name of ['orxA', 'orxB', 'orxC', 'orxD']) {
      await expect(view.suggestion(new RegExp(`^${name}\\b`)).first()).toBeVisible()
    }
    await view
      .suggestion(/^orxC\b/)
      .first()
      .click()
    await expectLanded(view, ORX_C, 2 * (ORX_C.end - ORX_C.start))
  })

  test('a gene ID finds the gene', async ({ page }) => {
    const view = await open(page)
    // JBrowse's Enter only resolves a feature's name or an exact reference name ("Unknown feature or sequence" for
    // an ID); the ID is found as a suggestion, which the user picks.
    await view.locationBox.fill('gene-LOC900001')
    await view.suggestion('orxA (gene-LOC900001)').click()
    await expectLanded(view, ORX_A, 2 * (ORX_A.end - ORX_A.start))
  })

  test('a transcript accession finds its gene region', async ({ page }) => {
    const view = await open(page)
    await view.search('XM_900003.1')
    await expectLanded(view, ORX_B, 2 * (ORX_B.end - ORX_B.start))
  })

  test('a reference sequence alias navigates to the sequence', async ({ page }) => {
    const view = await open(page)
    await view.search('chr2')
    await view.waitForRegion((r) => r.refName === 'NC_000002.1')
    await view.waitForBlocks()
  })

  test('an unknown name leaves the view where it was', async ({ page }) => {
    const view = await open(page)
    const before = await view.region()
    const pageErrors: Error[] = []
    page.on('pageerror', (e) => pageErrors.push(e))
    // JBrowse reports the miss only as a console error (Firefox gives just "Error" as text, so match the type);
    // that is the signal it has finished handling the search.
    const reported = page.waitForEvent('console', (m) => m.type() === 'error')
    await view.search('nosuchgene')
    await reported
    expect(await view.region()).toEqual(before)
    expect(pageErrors).toEqual([])
  })
})
