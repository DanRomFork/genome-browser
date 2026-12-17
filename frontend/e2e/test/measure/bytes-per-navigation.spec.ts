import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { get } from 'node:https'
import type { Page, Request } from '@playwright/test'
import { expect, test } from '../../support/fixtures.ts'
import { LinearGenomeView } from '../pages/linear-genome-view.ts'

/**
 * Local-only measurement (npm run measure, never in CI): how many requests and bytes one navigation costs, per
 * category, for every assembly of a running stack. It replaces the assumption in system design section 2.
 *
 * Conditions: Chromium, Desktop Chrome viewport (1280x720, scale 1), 50 kb windows, anonymous, a fresh browser
 * context per assembly with the HTTP cache ON. Later steps are cheaper when files are already cached; that is what a
 * user sees within a session. Bytes are response headers plus encoded body from request.sizes(); a response served
 * from the cache has no network bytes.
 */

const WINDOW = 50_000
const ZOOMED_OUT = 500_000
const QUIET_MS = 1000
const CATEGORIES = ['genome', 'markers', 'api', 'app'] as const
type Category = (typeof CATEGORIES)[number]
type Bucket = Record<Category, { requests: number; bytes: number }>
interface Step {
  name: string
  region: string
  buckets: Bucket
}
interface Summary {
  accession: string
  organism: string
  cold: Step
  navigations: Step[]
  mean: Bucket
  max: Bucket
}

interface Assembly {
  accession: string
  organism: { scientific_name: string }
  sequences: { name: string; length: number }[]
  annotation_sets: { id: string; is_default: boolean }[]
}

const stateFile = join(import.meta.dirname, '..', '..', '.state', 'measure.json')
const baseUrl = process.env.MEASURE_BASE_URL ?? 'https://localhost'

function fetchJson(url: string): Promise<unknown> {
  return new Promise((resolve, reject) => {
    get(url, { rejectUnauthorized: false }, (res) => {
      const chunks: Buffer[] = []
      res.on('data', (c: Buffer) => chunks.push(c))
      res.on('end', () => {
        if (res.statusCode !== 200) reject(new Error(`GET ${url}: ${String(res.statusCode)}`))
        else resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')))
      })
    }).on('error', reject)
  })
}

const assemblies = ((await fetchJson(`${baseUrl}/api/v1/assemblies`)) as { assemblies: Assembly[] }).assemblies
const results: Summary[] = []

const emptyBucket = (): Bucket => ({
  genome: { requests: 0, bytes: 0 },
  markers: { requests: 0, bytes: 0 },
  api: { requests: 0, bytes: 0 },
  app: { requests: 0, bytes: 0 },
})

function categoryOf(url: string): Category {
  const path = new URL(url).pathname
  if (path.startsWith('/data/')) return 'genome'
  if (/^\/api\/v1\/assemblies\/[^/]+\/markers$/.test(path)) return 'markers'
  if (path.startsWith('/api/')) return 'api'
  return 'app'
}

/** Counts requests and bytes into the current bucket and knows when the network has been quiet. */
class Meter {
  current = emptyBucket()
  private inFlight = 0
  private lastActivity = Date.now()
  private readonly pending: Promise<void>[] = []

  constructor(page: Page) {
    page.on('request', () => {
      this.inFlight++
      this.lastActivity = Date.now()
    })
    page.on('requestfinished', (request) => {
      const bucket = this.current
      this.pending.push(this.count(request, bucket))
      this.done()
    })
    page.on('requestfailed', (request) => {
      this.current[categoryOf(request.url())].requests++
      this.done()
    })
  }

  private done(): void {
    this.inFlight--
    this.lastActivity = Date.now()
  }

  private async count(request: Request, bucket: Bucket): Promise<void> {
    const sizes = await request.sizes()
    const entry = bucket[categoryOf(request.url())]
    entry.requests++
    entry.bytes += sizes.responseHeadersSize + sizes.responseBodySize
  }

  /** Resolves when no request has been in flight for QUIET_MS, with every size read. */
  async settle(): Promise<Bucket> {
    while (this.inFlight > 0 || Date.now() - this.lastActivity < QUIET_MS) {
      await new Promise((resolve) => setTimeout(resolve, 100))
    }
    await Promise.all(this.pending.splice(0))
    const bucket = this.current
    this.current = emptyBucket()
    return bucket
  }
}

const kb = (bytes: number): string => (bytes / 1024).toFixed(1)

function row(name: string, b: Bucket): string {
  const cells = CATEGORIES.map(
    (c) => `${Number(b[c].requests.toFixed(2)).toString().padStart(5)} / ${kb(b[c].bytes).padStart(8)}`,
  )
  return `${name.padEnd(8)} ${cells.join('  ')}`
}

function printSummary(s: Summary): void {
  const header = `${''.padEnd(8)} ${CATEGORIES.map((c) => c.padStart(15)).join('  ')}`
  const lines = [
    `${s.organism} (${s.accession}): requests / KB per category`,
    header,
    row('S0 cold', s.cold.buckets),
    ...s.navigations.map((n) => row(n.name, n.buckets)),
    row('mean', s.mean),
    row('max', s.max),
  ]
  console.log(`\n${lines.join('\n')}\n`)
}

function aggregate(steps: Step[]): { mean: Bucket; max: Bucket } {
  const mean = emptyBucket()
  const max = emptyBucket()
  for (const c of CATEGORIES) {
    for (const key of ['requests', 'bytes'] as const) {
      const values = steps.map((s) => s.buckets[c][key])
      mean[c][key] = values.reduce((a, b) => a + b, 0) / Math.max(values.length, 1)
      max[c][key] = Math.max(0, ...values)
    }
  }
  return { mean, max }
}

const region = (seq: string, length: number, start1: number, width: number): string =>
  `${seq}:${String(start1)}..${String(Math.min(start1 + width - 1, length))}`

if (assemblies.length === 0) {
  test('no assemblies to measure', () => {
    test.skip(true, `no assemblies at ${baseUrl}/api/v1/assemblies (is the stack up and imported?)`)
  })
}

for (const asm of assemblies) {
  test(`bytes per navigation: ${asm.accession}`, async ({ page }) => {
    const first = asm.sequences.at(0)
    const second = asm.sequences.at(1)
    if (!first) throw new Error(`${asm.accession} has no sequences`)
    const set = asm.annotation_sets.find((s) => s.is_default)
    if (!set) throw new Error(`${asm.accession} has no default annotation set`)
    const view = new LinearGenomeView(page, { trackId: `annotations-${set.id}` })
    const meter = new Meter(page)

    const start0 = first.length < 1_100_000 ? 1 : 1_000_001
    const at = (start1: number, width = WINDOW) => region(first.name, first.length, Math.max(start1, 1), width)
    const settleView = async (): Promise<Bucket> => {
      await view.waitForBlocks()
      return meter.settle()
    }

    // S0: cold open, bundle and config included.
    const openAt = at(start0)
    await page.goto(`/?assembly=${asm.accession}&loc=${openAt}`)
    await expect(view.locationBox).toHaveValue(/\.\./)
    const cold: Step = { name: 'S0', region: openAt, buckets: await settleView() }

    const navigations: Step[] = []
    const navigate = async (name: string, location: string): Promise<void> => {
      meter.current = emptyBucket()
      await view.search(location)
      // JBrowse fits the region to the pixel width, so the start and end land within a fraction of a percent.
      const m = /^(\S+):(\d+)\.\.(\d+)$/.exec(location)
      if (!m?.[1] || !m[2] || !m[3]) throw new Error(`cannot parse '${location}'`)
      const [refName, want0, wantEnd] = [m[1], Number(m[2]) - 1, Number(m[3])]
      const tolerance = (wantEnd - want0) * 0.02
      await view.waitForRegion(
        (r) =>
          r.refName === refName && Math.abs(r.start - want0) <= tolerance && Math.abs(r.end - wantEnd) <= tolerance,
      )
      await view.waitForBlocks()
      navigations.push({ name, region: location, buckets: await settleView() })
    }

    // Navigation goes through the location box, as a user would; locations are 1-based.
    let start = start0
    for (const n of ['N1', 'N2', 'N3']) {
      start += WINDOW
      await navigate(n, at(start))
    }
    const centre = start + WINDOW / 2
    const outStart = Math.max(centre - ZOOMED_OUT / 2, 1)
    await navigate('N4', at(outStart, ZOOMED_OUT))
    const newStart = Math.min(start0 + 10 * WINDOW, Math.max(first.length - WINDOW, 1))
    await navigate('N5', at(newStart))
    if (second) await navigate('N6', region(second.name, second.length, 1, WINDOW))

    const summary: Summary = {
      accession: asm.accession,
      organism: asm.organism.scientific_name,
      cold,
      navigations,
      ...aggregate(navigations),
    }
    results.push(summary)
    mkdirSync(dirname(stateFile), { recursive: true })
    writeFileSync(
      stateFile,
      `${JSON.stringify({ window_bp: WINDOW, viewport: page.viewportSize(), results }, null, 2)}\n`,
    )
    printSummary(summary)
  })
}
