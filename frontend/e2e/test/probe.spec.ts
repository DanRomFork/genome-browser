import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

// Facts about the tiny fixture (0-based, half-open), from its GFF3.
const ORXA_EXON_2 = [600, 800] as const
const ORXA_TRANSCRIPT_2_EXON_2 = [1000, 1400] as const
const ORXA_EXONS = [
  [200, 400],
  [600, 800],
  [1000, 1400],
] as const
const ORXB_MID_EXON = [1600, 1800] as const
// 5 kb over about 988 px is about 5 bp per pixel; allow two pixels.
const TOLERANCE_BP = 10

interface ProbeFeature {
  gffId?: string
  uniqueId: string
  type: string
  name?: string
  start: number
  end: number
  strand: number
  parent?: { gffId: string; type: string }
  children: { gffId: string; type: string; start: number; end: number }[]
  clickCoord: number | null
}
interface ProbeResult {
  range?: { assemblyName: string; refName: string; start: number; end: number }[]
  feature?: ProbeFeature
}

async function openProbe(page: Page): Promise<LinearGenomeView> {
  await page.goto('/__probe/')
  const view = new LinearGenomeView(page)
  await view.waitForFeatures()
  await expect(page.getByRole('combobox', { name: 'Search for location' })).toHaveValue(/NC_000001\.1:1\.\.5,000/)
  return view
}

async function result(page: Page): Promise<ProbeResult> {
  const output = page.getByTestId('probe-result')
  await expect(output).not.toBeEmpty()
  return JSON.parse((await output.textContent()) ?? '') as ProbeResult
}

async function featureFromMenu(page: Page, view: LinearGenomeView): Promise<ProbeFeature> {
  await view.menuItem('Probe: feature').click()
  const { feature } = await result(page)
  if (!feature) throw new Error('probe returned no feature')
  return feature
}

function inside(coord: number | null, [start, end]: readonly [number, number]): boolean {
  return coord !== null && coord >= start && coord < end
}

test.describe('JBrowse probe', () => {
  test('a rubber-band drag selects the aimed range and offers our menu item', async ({ page }) => {
    const view = await openProbe(page)
    await view.dragSelect(1000, 2000)
    await expect(view.menuItem('Zoom to region')).toBeVisible()
    await view.menuItem('Probe: range').click()
    const { range } = await result(page)
    expect(range).toHaveLength(1)
    expect(range?.[0]?.refName).toBe('NC_000001.1')
    expect(Math.abs((range?.[0]?.start ?? 0) - 1000)).toBeLessThanOrEqual(TOLERANCE_BP)
    expect(Math.abs((range?.[0]?.end ?? 0) - 2000)).toBeLessThanOrEqual(TOLERANCE_BP)
  })

  test('right-clicking a transcript row in an exon gives that mRNA and the click is in the exon', async ({ page }) => {
    const view = await openProbe(page)
    await view.rightClickRow(700, 0)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900001.1')
    expect(feature.type).toBe('mRNA')
    expect(feature.uniqueId).not.toBe(feature.gffId)
    expect(feature.parent).toEqual({ gffId: 'gene-LOC900001', type: 'gene' })
    expect(feature.children.map((c) => [c.start, c.end])).toEqual(ORXA_EXONS.map(([s, e]) => [s, e]))
    expect(inside(feature.clickCoord, ORXA_EXON_2), `clickCoord ${String(feature.clickCoord)}`).toBe(true)
    const exon = feature.children.find((c) => inside(feature.clickCoord, [c.start, c.end]))
    expect(exon?.gffId).toBe('exon-XM_900001.1-2')
  })

  test('right-clicking a transcript row in an intron lands in no exon', async ({ page }) => {
    const view = await openProbe(page)
    await view.rightClickRow(500, 0)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900001.1')
    expect(feature.clickCoord).not.toBeNull()
    expect(feature.children.some((c) => inside(feature.clickCoord, [c.start, c.end]))).toBe(false)
    expect(feature.clickCoord).toBeGreaterThanOrEqual(400)
    expect(feature.clickCoord).toBeLessThan(600)
  })

  test('the second transcript of orxA is told apart by its row', async ({ page }) => {
    const view = await openProbe(page)
    await view.rightClickRow(1200, 1)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900002.1')
    expect(inside(feature.clickCoord, ORXA_TRANSCRIPT_2_EXON_2), `clickCoord ${String(feature.clickCoord)}`).toBe(true)
    const exon = feature.children.find((c) => inside(feature.clickCoord, [c.start, c.end]))
    expect(exon?.gffId).toBe('exon-XM_900002.1-2')
  })

  test('right-clicking the gene label area gives the gene', async ({ page }) => {
    const view = await openProbe(page)
    await view.rightClickGeneLabel(700)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('gene-LOC900001')
    expect(feature.type).toBe('gene')
    expect(feature.parent).toBeUndefined()
    expect(feature.name).toBe('orxA')
  })

  test('a minus-strand transcript has its exons in ascending genomic order', async ({ page }) => {
    const view = await openProbe(page)
    await view.rightClickRow(1700, 0)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900003.1')
    expect(feature.strand).toBe(-1)
    expect(feature.children.map((c) => c.gffId)).toEqual([
      'exon-XM_900003.1-3',
      'exon-XM_900003.1-2',
      'exon-XM_900003.1-1',
    ])
    const starts = feature.children.map((c) => c.start)
    expect(starts).toEqual([...starts].sort((a, b) => a - b))
    expect(inside(feature.clickCoord, ORXB_MID_EXON), `clickCoord ${String(feature.clickCoord)}`).toBe(true)
  })

  test('the probe page loads and draws features without CSP violations', async ({ page }) => {
    // The auto csp fixture fails the test on any violation; this one only has to render and interact.
    const view = await openProbe(page)
    await expect(view.overlays.first()).toBeVisible()
    await view.dragSelect(1000, 2000)
    await expect(view.menuItem('Probe: range')).toBeVisible()
  })
})

// JBrowse draws a track in blocks of about 800 px, one feature overlay per block. These pin that the page object
// finds features in the second block and handles a feature drawn in both.
test.describe('blocks', () => {
  test('a feature in the second block is found and identified', async ({ page }) => {
    const view = await openProbe(page)
    // orxC [3000, 3600) starts past the first block (x > 815) in this 1200 bp window.
    await view.goTo('NC_000001.1:2001..3200')
    const before = await view.overlayAt(2100)
    const { box } = await view.overlayAt(3100)
    expect(box.x, 'a later block than the one at 2100').toBeGreaterThan(before.box.x)

    const rows = await view.rowsAt(3100)
    expect(rows.filter((r) => r.kind === 'transcript')).toHaveLength(1)
    expect(rows.filter((r) => r.kind === 'gene')).toHaveLength(1)

    await view.rightClickRow(3100, 0)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900004.1')
    expect(feature.parent?.gffId).toBe('gene-LOC900003')
    expect(inside(feature.clickCoord, [3000, 3600]), `clickCoord ${String(feature.clickCoord)}`).toBe(true)
  })

  test('a feature drawn in two blocks is counted once per block', async ({ page }) => {
    const view = await openProbe(page)
    // A block boundary falls inside orxC here, so orxC straddles the boundary.
    await view.goTo('NC_000001.1:2501..3500')
    const first = await view.overlayAt(3100)
    const second = await view.overlayAt(3450)
    expect(second.box.x).toBeGreaterThan(first.box.x)

    for (const bp of [3100, 3450]) {
      const rows = await view.rowsAt(bp)
      expect(
        rows.filter((r) => r.kind === 'transcript'),
        `transcript rows at ${String(bp)}`,
      ).toHaveLength(1)
      expect(
        rows.filter((r) => r.kind === 'gene'),
        `gene rows at ${String(bp)}`,
      ).toHaveLength(1)
    }

    await view.rightClickRow(3450, 0)
    const feature = await featureFromMenu(page, view)
    expect(feature.gffId).toBe('rna-XM_900004.1')
  })
})
