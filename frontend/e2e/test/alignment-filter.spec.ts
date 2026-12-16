import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { gunzipSync } from 'node:zlib'
import type { Page } from '@playwright/test'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView, type Row } from './pages/linear-genome-view.ts'

const ACCESSION = 'GCF_000000001.1'
const TRACK = 'annotations-ncbi-refseq-e2e'
const ALIGNMENT_ID = '6f1c2a3e-8b7d-4e5f-9a10-2c3d4e5f6a7b' // the tiny fixture's cDNA_match row (generate-tiny.mjs)
const FIXTURE_GFF = resolve(
  dirname(fileURLToPath(import.meta.url)),
  '../../../test/fixtures/tiny/genomes/all/GCF/000/000/001/GCF_000000001.1_spike/GCF_000000001.1_spike_genomic.gff.gz',
)
const NINE_TYPES = 9
// orxA spans 200..1400 on NC_000001.1; at 1200 two transcripts overlap (rows). A cDNA_match over the gene would add a third.
const ORXA_BP = 1200

// orxA's extent on NC_000001.1 (0-based, half-open): its two transcripts span the whole gene, and so does the
// cDNA_match of the fixture. orxB, also under ORXA_BP, starts at 1100 and is told apart by its x.
const ORXA = { start: 200, end: 1400 }
// JBrowse draws a feature a few px past its end (observed: about 9 px, in all three browsers).
const START_TOLERANCE_PX = 6
const END_TOLERANCE_PX = 15

interface OrxARows {
  /** Hover rectangles that start and end where orxA does, shortest first. */
  spanning: Row[]
  /** The ones taller than the shortest: a feature drawn with a label of its own, unlike a transcript row. */
  taller: Row[]
}

/** The rows at ORXA_BP whose horizontal extent is orxA's, from the page object's bp-to-x mapping. */
async function orxARows(v: LinearGenomeView): Promise<OrxARows> {
  const rows = await v.rowsAt(ORXA_BP)
  const x0 = await v.bpToX(ORXA.start)
  const x1 = await v.bpToX(ORXA.end)
  const spanning = rows
    .filter(
      (r) =>
        r.kind === 'transcript' &&
        Math.abs(r.x - x0) <= START_TOLERANCE_PX &&
        Math.abs(r.x + r.width - x1) <= END_TOLERANCE_PX,
    )
    .sort((a, b) => a.height - b.height)
  const shortest = spanning[0]?.height ?? 0
  return { spanning, taller: spanning.filter((r) => r.height > shortest + 2) }
}

const view = (page: Page) => new LinearGenomeView(page, { trackId: TRACK })

test.describe('alignment records are hidden', () => {
  test('the imported GFF has no alignment rows and keeps the genes', async ({ request }) => {
    const res = await request.get(`/data/${ACCESSION}/ncbi-refseq-e2e/genes.gff.gz`)
    expect(res.ok()).toBe(true)
    const text = gunzipSync(await res.body()).toString()
    const types = new Set(
      text
        .split('\n')
        .filter((l) => l !== '' && !l.startsWith('#'))
        .map((l) => l.split('\t')[2]),
    )
    expect([...types].sort()).toEqual(['exon', 'gene', 'mRNA'])
    expect(text).not.toContain('cDNA_match')
    expect(text).not.toContain(ALIGNMENT_ID)
  })

  test('the API config filters every alignment type on the annotation track', async ({ request }) => {
    const res = await request.get(`/api/v1/assemblies/${ACCESSION}/jbrowse-config`)
    expect(res.ok()).toBe(true)
    const config = (await res.json()) as { tracks: { trackId: string; displays?: { jexlFilters?: string[] }[] }[] }
    const filters = config.tracks.find((t) => t.trackId === TRACK)?.displays?.[0]?.jexlFilters ?? []
    expect(filters).toHaveLength(NINE_TYPES)
    expect(filters).toContain("get(feature,'type')!='cDNA_match'")
  })

  test('the first gene region shows its two transcripts and no alignment row', async ({ page }) => {
    await page.goto(`/?loc=NC_000001.1:1..2000`)
    const v = view(page)
    await v.waitForFeatures()
    await v.waitForBlocks()
    const rows = await orxARows(v)
    expect(rows.spanning).toHaveLength(2) // the two transcripts
    expect(rows.taller).toHaveLength(0)
  })

  // The e2e import already drops the row, so the config filter is proved here instead: the track is pointed (by
  // intercepting the config) at an uncompressed copy of the fixture GFF that still contains the cDNA_match row, and the
  // API's own `displays` decide whether it is drawn. Without them the extra row shows, so the check can fail.
  async function openWithAlignmentRow(page: Page, keepDisplays: boolean): Promise<LinearGenomeView> {
    const gff = gunzipSync(readFileSync(FIXTURE_GFF)).toString()
    expect(gff).toContain(ALIGNMENT_ID)
    await page.route('**/alignment-test.gff', (route) => route.fulfill({ contentType: 'text/plain', body: gff }))
    await page.route(`**/api/v1/assemblies/${ACCESSION}/jbrowse-config`, async (route) => {
      const response = await route.fetch()
      const config = (await response.json()) as { tracks: Record<string, unknown>[] }
      const track = config.tracks.find((t) => t.trackId === TRACK)
      if (!track) throw new Error('annotation track not in the config')
      track.adapter = {
        type: 'Gff3Adapter',
        gffLocation: { uri: `/data/${ACCESSION}/alignment-test.gff`, locationType: 'UriLocation' },
      }
      if (!keepDisplays) delete track.displays
      await route.fulfill({ response, json: config })
    })
    await page.goto(`/?loc=NC_000001.1:1..2000`)
    const v = view(page)
    await v.waitForFeatures()
    await v.waitForBlocks()
    return v
  }

  test('render proof: the alignment row is drawn without the display filters and hidden with them', async ({
    page,
    context,
    browserName,
  }) => {
    // Two page loads and two hover scans down the block: about 12 s on Chromium and Firefox, about 33 s on WebKit
    // (measured), which is over the default 30 s. slow() triples the timeout on WebKit only.
    test.slow(browserName === 'webkit', 'WebKit takes about 33 s here')
    const unfiltered = await openWithAlignmentRow(page, false)
    const withRow = await orxARows(unfiltered)
    const other = await context.newPage()
    const filtered = await openWithAlignmentRow(other, true)
    const withoutRow = await orxARows(filtered)
    // Both views draw orxA's two transcripts; only the unfiltered one also draws the cDNA_match over the gene, which
    // has the gene's extent and a label of its own, so it is the one row taller than the transcript rows.
    expect(withoutRow.spanning).toHaveLength(2)
    expect(withoutRow.taller).toHaveLength(0)
    expect(withRow.spanning).toHaveLength(3)
    expect(withRow.taller).toHaveLength(1)
  })
})
