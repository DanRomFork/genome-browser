import type { Page } from '@playwright/test'
import {
  createThread,
  deleteComment,
  isAbortNoise,
  isMarkersAbort,
  throwawayUser,
  type CreatedThread,
  type ThrowawayUser,
} from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const SPIKE = 'GCF_000000001.1'
const TINY2 = 'GCF_000000002.1'
const SPIKE_LABEL = 'Spikeus testensis spike (GCF_000000001.1)'
const TINY2_LABEL = 'Tinyus secundus tiny2 (GCF_000000002.1)'
// Both fixture sets are imported as release E2E, so the annotation track id is the same on both genomes.
const TRACK = 'annotations-ncbi-refseq-e2e'
// 0-based, half-open. A thread on the spike's NC_000001.1, 1,001..1,200 (1-based).
const THREAD_AT = { assembly: SPIKE, sequence: 'NC_000001.1', start: 1000, end: 1200 }
const SPIKE_LOC = 'NC_000001.1:2001..3000'
const BODY = `A spike thread seen from the other genome. [${String(Date.now())}]`

// A genome switch remounts the view; on WebKit that has taken more than the default 5 s.
const SWITCH_TIMEOUT = 15_000
const select = (page: Page) => page.getByRole('combobox', { name: 'Genome' })
const chromosome = (page: Page) => page.getByRole('combobox', { name: 'Chromosome' })
const annotations = (page: Page) => new LinearGenomeView(page, { trackId: TRACK })
const comments = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })
const problemsOf = (problems: string[]): string[] => problems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p))

// The catalog sorts by organism name, so the spike comes first and tiny2 is the other option. One throwaway user and one
// thread (one write per project run) serve the thread cases; nothing here draws on alice or bob.
test.describe('assembly switcher with two genomes', () => {
  test.setTimeout(120_000)
  test.describe.configure({ mode: 'serial' })
  let author: ThrowawayUser | undefined
  let thread: CreatedThread | undefined

  test.beforeAll(async () => {
    test.setTimeout(180_000)
    author = await throwawayUser('switch')
    thread = await createThread(author.api, THREAD_AT, BODY)
  })

  test.afterAll(async () => {
    test.setTimeout(60_000)
    if (!author) return
    try {
      if (thread) await deleteComment(author.api, thread.commentId)
    } finally {
      await author.api.dispose()
    }
  })

  test('two genomes, the spike first and open on /', async ({ page, pageProblems }) => {
    await page.goto('/')
    await annotations(page).waitForFeatures()
    await expect(select(page)).toBeEnabled()
    await expect(select(page).getByRole('option')).toHaveText([SPIKE_LABEL, TINY2_LABEL])
    await expect(select(page)).toHaveValue(SPIKE)
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('selecting the other genome opens it from its start, without loc or thread, and Back and Forward follow', async ({
    page,
    pageProblems,
  }) => {
    await page.goto(`/?assembly=${SPIKE}&loc=${SPIKE_LOC}&thread=${thread?.threadId ?? ''}`)
    const view = annotations(page)
    await view.waitForFeatures()
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')
    const spikeUrl = page.url()
    const spikeTitle = await page.title()
    expect(spikeTitle).toContain('Spikeus testensis')

    await select(page).selectOption(TINY2)
    await expect(select(page)).toHaveValue(TINY2)
    await expect.poll(() => new URL(page.url()).searchParams.get('assembly')).toBe(TINY2)
    const params = new URL(page.url()).searchParams
    expect(params.has('loc')).toBe(false)
    expect(params.has('thread')).toBe(false)
    await expect(page.getByRole('heading', { level: 2, name: /Tinyus secundus/ })).toContainText('tiny2')
    await expect(view.locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })
    await view.waitForFeatures()
    await view.waitForBlocks()
    await expect(page).not.toHaveTitle(spikeTitle)
    await expect(page).toHaveTitle(/Tinyus secundus tiny2/)

    // Back: the spike at its earlier place, with its features drawn.
    await page.goBack()
    await expect.poll(() => page.url()).toBe(spikeUrl)
    await expect(select(page)).toHaveValue(SPIKE)
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')
    await view.waitForFeatures()
    await view.waitForBlocks()
    await expect(page).toHaveTitle(spikeTitle)

    // Forward: tiny2 again.
    await page.goForward()
    await expect.poll(() => new URL(page.url()).searchParams.get('assembly')).toBe(TINY2)
    await expect(select(page)).toHaveValue(TINY2)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })
    await view.waitForFeatures()
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('a gene search on the second genome lands on its gene', async ({ page, pageProblems }) => {
    await page.goto('/')
    const view = annotations(page)
    await view.waitForFeatures()
    await select(page).selectOption(TINY2)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })
    await view.waitForFeatures()

    await view.search('tinA')
    // tinA is 501..1,700 (1-based) on NC_000011.1; the landing view may add padding but stays near the gene.
    const region = await view.waitForRegion(
      (r) => r.refName === 'NC_000011.1' && r.start <= 500 && r.end >= 1700 && r.end - r.start < 3000,
    )
    expect(region.refName).toBe('NC_000011.1')
    await view.waitForBlocks()
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('a spike thread opened on the other genome points to its own genome', async ({ page, pageProblems }) => {
    if (!thread) throw new Error('no thread')
    await page.goto(`/?assembly=${TINY2}&thread=${thread.threadId}`)
    const panel = page.getByRole('complementary', { name: 'Comments' })
    await expect(panel.getByText('This thread is on another genome.')).toBeVisible()
    await expect(select(page)).toHaveValue(TINY2)

    await panel.getByRole('link', { name: 'Open it there' }).click()
    await expect.poll(() => new URL(page.url()).searchParams.get('assembly')).toBe(SPIKE)
    expect(new URL(page.url()).searchParams.get('thread')).toBe(thread.threadId)
    await expect(select(page)).toHaveValue(SPIKE)
    await expect(panel.locator('.comment-body')).toHaveText([BODY])
    await expect(panel.getByText('This thread is on another genome.')).toHaveCount(0)
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('switching away and back remounts the view cleanly and the spike markers return', async ({
    page,
    pageProblems,
  }) => {
    await page.goto(`/?assembly=${SPIKE}&loc=NC_000001.1:501..2500`)
    const markers = comments(page)
    await markers.waitForFeatures()
    await markers.waitForBlocks()
    expect((await markers.rowsAt(1100)).length).toBeGreaterThanOrEqual(1)

    await select(page).selectOption(TINY2)
    await expect(select(page)).toHaveValue(TINY2)
    await annotations(page).waitForFeatures()
    await expect(annotations(page).locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })

    await select(page).selectOption(SPIKE)
    await expect(select(page)).toHaveValue(SPIKE)
    await expect(page.getByRole('heading', { level: 2, name: /Spikeus testensis/ })).toBeVisible()
    await annotations(page).waitForFeatures()
    await annotations(page).waitForBlocks()
    // Switching back returns to the place the spike was left at, so its marker is there without navigating.
    await expect(annotations(page).locationBox).toHaveValue('NC_000001.1:501..2,500')
    await markers.waitForFeatures()
    await markers.waitForBlocks()
    expect((await markers.rowsAt(1100)).length).toBeGreaterThanOrEqual(1)
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('switching back through the select returns to where you were, and places never cross genomes', async ({
    page,
    pageProblems,
  }) => {
    const view = annotations(page)
    const locParam = () => new URL(page.url()).searchParams.get('loc')
    const assemblyParam = () => new URL(page.url()).searchParams.get('assembly')
    const TINY2_PLACE = 'NC_000011.1:1501..2500'

    await page.goto('/')
    await view.waitForFeatures()
    await view.goTo(SPIKE_LOC)
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')
    await expect.poll(locParam).toBe(SPIKE_LOC)

    // The other genome opens at its default; a spike place must not be saved for it or applied to it.
    await select(page).selectOption(TINY2)
    await expect.poll(assemblyParam).toBe(TINY2)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })
    await view.waitForFeatures()
    await view.goTo(TINY2_PLACE)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1,501..2,500')
    await expect.poll(locParam).toBe(TINY2_PLACE)

    // Back to the spike through the select: its own panned place, in the box and in the URL.
    await select(page).selectOption(SPIKE)
    await expect.poll(assemblyParam).toBe(SPIKE)
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')
    await view.waitForFeatures()
    await view.waitForBlocks()
    await expect.poll(locParam).toBe(SPIKE_LOC)
    // Let any late location report from either view land, then check nothing was overwritten.
    await page.waitForTimeout(1500)
    expect(assemblyParam()).toBe(SPIKE)
    expect(locParam()).toBe(SPIKE_LOC)
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')

    // And tiny2 shows its own place, not the spike's and not its default.
    await select(page).selectOption(TINY2)
    await expect.poll(assemblyParam).toBe(TINY2)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1,501..2,500')
    await view.waitForFeatures()
    await expect.poll(locParam).toBe(TINY2_PLACE)
    await page.waitForTimeout(1500)
    expect(locParam()).toBe(TINY2_PLACE)
    await expect(view.locationBox).toHaveValue('NC_000011.1:1,501..2,500')
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('the Chromosome list shows the chromosomes, not the scaffold, and follows the genome', async ({
    page,
    pageProblems,
  }) => {
    await page.goto('/')
    await annotations(page).waitForFeatures()
    // Names with an optional first alias; the scaffold NW_000003.1 stays out of the list.
    const options = chromosome(page).getByRole('option')
    await expect(options).toHaveCount(2)
    await expect(options.nth(0)).toHaveText(/^NC_000001\.1( \(.+\))?$/)
    await expect(options.nth(1)).toHaveText(/^NC_000002\.1( \(.+\))?$/)
    await expect(chromosome(page)).toHaveValue('NC_000001.1')
    await expect(chromosome(page).getByRole('option', { name: /NW_000003/ })).toHaveCount(0)

    await select(page).selectOption(TINY2)
    await expect(select(page)).toHaveValue(TINY2)
    await expect(annotations(page).locationBox).toHaveValue('NC_000011.1:1..4,000', { timeout: SWITCH_TIMEOUT })
    const tiny2 = chromosome(page).getByRole('option')
    await expect(tiny2).toHaveCount(1)
    await expect(tiny2.first()).toHaveText(/^NC_000011\.1( \(.+\))?$/)
    await expect(chromosome(page)).toHaveValue('NC_000011.1')
    expect(problemsOf(pageProblems)).toEqual([])
  })

  test('choosing a chromosome shows all of it, replaces the URL loc, keeps the thread, and Other sequence shows on a scaffold', async ({
    page,
    pageProblems,
  }) => {
    if (!thread) throw new Error('no thread')
    const view = annotations(page)
    const param = (name: string) => new URL(page.url()).searchParams.get(name)
    await page.goto(`/?assembly=${SPIKE}&loc=${SPIKE_LOC}&thread=${thread.threadId}`)
    await view.waitForFeatures()
    await expect(view.locationBox).toHaveValue('NC_000001.1:2,001..3,000')
    await expect(page.getByRole('complementary', { name: 'Comments' }).locator('.comment-body')).toHaveText([BODY])
    const historyBefore = await page.evaluate(() => window.history.length)

    await chromosome(page).selectOption('NC_000002.1')
    await expect(view.locationBox).toHaveValue('NC_000002.1:1..3,000')
    await expect(chromosome(page)).toHaveValue('NC_000002.1')
    await expect.poll(() => param('loc')).toBe('NC_000002.1:1..3000')
    expect(param('thread')).toBe(thread.threadId)
    await expect(page.getByRole('complementary', { name: 'Comments' }).locator('.comment-body')).toHaveText([BODY])
    expect(await page.evaluate(() => window.history.length)).toBe(historyBefore)

    // A scaffold is reached through the location box; the list then shows it is not a chromosome.
    await view.goTo('NW_000003.1:1..500')
    await expect(view.locationBox).toHaveValue('NW_000003.1:1..500')
    await expect(chromosome(page).getByRole('option', { name: 'Other sequence' })).toBeAttached()
    await expect(chromosome(page)).toHaveValue('')
    await expect(chromosome(page).getByRole('option', { name: 'Other sequence' })).toBeDisabled()

    await chromosome(page).selectOption('NC_000001.1')
    await expect(view.locationBox).toHaveValue('NC_000001.1:1..5,000')
    await expect(chromosome(page).getByRole('option', { name: 'Other sequence' })).toHaveCount(0)
    expect(problemsOf(pageProblems)).toEqual([])
  })
})
